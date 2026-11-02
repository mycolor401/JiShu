package dev.jishu.agent

import android.util.Log
import dev.jishu.agent.ui.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * 调试自检通道（只在可调试的安装包上生效）。
 *
 * 存在的理由：机枢的多数工具要模型来调用，验证时不必每次都配 key、走一轮对话。
 *
 * 触发方式（二选一）：
 * 1. 启动 Activity 时带 extra：adb shell am start -n dev.jishu.agent/.MainActivity \
 *        --es selftest '{"calls":[{"tool":"app_list","args":{"query":"微信"}}]}'
 * 2. 存在 files/selftest.json（内容同上）；跑完自动删除，避免每次启动重复执行。
 *
 * 结果写到 files/selftest.out，另在 files/selftest.diag 记录触发与失败原因（排障用）。
 * 普通用户不会碰到：没有任何界面会创建这些文件或带这个 extra。
 */
object SelfTest {

    private const val TAG = "JiShu"
    private const val IN = "selftest.json"
    private const val OUT = "selftest.out"
    private const val DIAG = "selftest.diag"

    fun maybeRun(state: AppState, intentJson: String?) {
        val appCtx = state.ctx.applicationContext
        val dir = appCtx.filesDir
        writeDiag(dir, "enter: extraLen=${intentJson?.length ?: -1} flags=${appCtx.applicationInfo.flags}")
        if (appCtx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return

        var src = "intent"
        var json = intentJson?.takeIf { it.isNotBlank() }
        if (json == null) {
            val f = File(dir, IN)
            if (f.isFile) {
                src = "file"
                json = runCatching { f.readText() }.getOrElse {
                    writeDiag(dir, "读取 selftest.json 失败：${it.javaClass.simpleName} ${it.message}")
                    return
                }
            }
        }
        if (json == null) return

        val calls = runCatching { JSONObject(json).optJSONArray("calls") }.getOrNull()
        if (calls == null) {
            writeDiag(dir, "解析失败（$src）：$json")
            return
        }
        writeDiag(dir, "开始执行（来源=$src，共 ${calls.length()} 个调用）")

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val sb = StringBuilder()
            val rt = runCatching { state.runtime() }.getOrElse {
                writeDiag(dir, "runtime 初始化失败：${it.javaClass.simpleName} ${it.message}")
                return@launch
            }
            for (i in 0 until calls.length()) {
                val c = runCatching { calls.getJSONObject(i) }.getOrNull() ?: continue
                val name = c.optString("tool")
                val args = c.optJSONObject("args")?.toString() ?: "{}"
                val t0 = System.currentTimeMillis()
                val r = state.registry.execute(name, args, "selftest-$i", rt)
                val ms = System.currentTimeMillis() - t0
                sb.append("### ").append(name).append("  ").append(ms).append("ms  ok=")
                    .append(r.ok).append('\n')
                sb.append("args: ").append(args).append('\n')
                sb.append(r.output).append("\n\n")
            }
            val wrote = runCatching { File(dir, OUT).writeText(sb.toString()) }
            writeDiag(
                dir,
                if (wrote.isSuccess) "执行完成，结果已写入 $OUT" else "写入 $OUT 失败：${wrote.exceptionOrNull()?.message}",
            )
            if (src == "file") runCatching { File(dir, IN).delete() }
            Log.i(TAG, "自检结束")
        }
    }

    private fun writeDiag(dir: File, msg: String) {
        runCatching { File(dir, DIAG).writeText(msg + "\n") }
        Log.i(TAG, "自检：$msg")
    }
}
