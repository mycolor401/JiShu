package dev.jishu.agent.core

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 引擎持久化日志。
 *
 * 为什么需要它：logcat 是环形 buffer，一次「莫名断开」发生后，
 * 现场的 AgentEngine / AppState 日志往往已被后续日志冲掉，事后无法复盘
 * （实测 14:56 的断开日志到 15:33 就一条不剩）。这里把关键节点追加写到
 * App 外部文件，断开后直接拉文件就能看到「断在哪一步」。
 *
 * 设计约束：
 *  - 写文件必须 runCatching 包裹：任何 IO 失败都不能反噬主流程；
 *  - 只记结构化节点（轮次 / stream 起止 / 工具 / 压缩 / 取消 / 异常），
 *    不记消息正文与工具参数，避免文件膨胀，也避免把敏感内容落盘；
 *  - 带上限：超过 1MB 截断到后半，既防无限增长，又保留最近的现场；
 *  - 双写：logcat（实时调试）+ 文件（断开后复盘）互为补充。
 *
 * 落盘位置优先 getExternalFilesDir（/sdcard/Android/data/<pkg>/files/engine.log），
 * 文件管理器或 root 都能直接看；取不到再退回 App 私有 filesDir。
 */
object EngineLog {
    @Volatile
    private var file: File? = null

    // 只用本地时区分秒，够用来对齐事件先后，不引入额外依赖
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** 进 App 时初始化一次即可；重复调用安全。 */
    fun init(context: Context) {
        if (file != null) return
        val dir = runCatching { context.getExternalFilesDir(null) }.getOrNull() ?: context.filesDir
        file = File(dir, "engine.log")
    }

    /** 当前日志文件绝对路径，供「导出/查看」用；未初始化返回空串。 */
    fun path(): String = file?.absolutePath ?: ""

    @Synchronized
    fun log(tag: String, msg: String) {
        val line = "${timeFmt.format(Date())} [$tag][${Thread.currentThread().name}] $msg"
        // logcat 实时一份，抓包/连 IDE 时看
        Log.d("EngineLog", line)
        val f = file ?: return
        runCatching {
            // 超过 1MB 砍掉前半，保留最近的现场，防止无限增长
            if (f.length() > 1_000_000L) {
                val old = f.readText()
                f.writeText(old.substring(old.length / 2))
            }
            f.appendText(line + "\n")
        }
    }
}
