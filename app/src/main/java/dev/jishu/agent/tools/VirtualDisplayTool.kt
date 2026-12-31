package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolRiskPolicy
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.gui.VirtualDisplayControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 虚拟屏管理（vdisplay）：在第二块屏上跑应用，主屏不受影响。
 *
 * 实现走 root 常驻进程 + PUBLIC VirtualDisplay（见 [VirtualDisplayControl]）。
 * 关键能力：
 *  - 控件树可读（这块屏是无障碍认可的「有效显示」），ui_dump / ui_find / click_text 都能用
 *  - 截图走 daemon 直出（30~46ms），不是 screencap 的 350ms
 *  - isolate=true 时禁掉该应用的通知、并拒绝它抢音频焦点
 *
 * 隔离的边界（别承诺做不到的事）：Android 的音频与通知按 **UID** 管，不按屏幕。
 * 同一个应用在主屏和虚拟屏是同一个 UID，所以这里隔离的是「这个应用」，
 * 不是「只隔离虚拟屏上的那一个实例」。
 */
class VirtualDisplayTool : Tool {

    override val spec = ToolSpec(
        name = "vdisplay",
        description = """虚拟屏管理：create 起一块屏、resize 无级改尺寸、destroy 销毁、list 查看、
launch 起应用（isolate=true 时同时禁通知+拒绝抢音频焦点）、isolate 单独调整某应用的隔离。
虚拟屏是独立的一块屏：主屏焦点、触控、键盘都不受影响；能读控件树、能按文字点。""",
        schema = objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("create", "resize", "destroy", "list", "launch", "isolate")),
                "width" to prop("integer", "宽（像素），默认跟随真机 1440"),
                "height" to prop("integer", "高（像素），默认跟随真机 3168"),
                "dpi" to prop("integer", "密度，默认跟随真机 640"),
                "package" to prop("string", "launch / isolate 用：包名"),
                "isolate" to prop("boolean", "launch 时是否隔离该应用（禁通知+拒音频焦点），默认 true"),
                "on" to prop("boolean", "isolate 动作：true 开启隔离，false 还原"),
            ),
            listOf("action"),
        ),
        // spec 风险是兜底上限；实际分级按 action 走 riskFor（list LOW、resize MEDIUM…）
        risk = Risk.HIGH,
    )

    override fun riskFor(args: JSONObject): Risk =
        ToolRiskPolicy.vdisplayRisk(
            args.optString("action"),
            // launch 的 isolate 默认 true（与 run 里 optBoolean 默认一致），
            // 分级必须按实际会发生的隔离行为算，不能按模型没写的参数算
            args.optBoolean("isolate", true),
        )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        when (val a = args.optString("action").trim()) {
            "create" -> create(rt, args)
            "resize" -> resize(rt, args)
            "destroy" -> destroy(rt)
            "list" -> list(rt)
            "launch" -> launch(rt, args)
            "isolate" -> isolate(rt, args)
            else -> throw ToolError("未知 action：$a（可用 create / resize / destroy / list / launch / isolate）")
        }
    }

    private fun create(rt: ToolRuntime, args: JSONObject): String {
        val w = args.optInt("width", 1440)
        val h = args.optInt("height", 3168)
        val dpi = args.optInt("dpi", 640)
        val i = VirtualDisplayControl.create(rt, w, h, dpi)
            ?: run {
                val log = VirtualDisplayControl.daemonLog(rt)
                throw ToolError(
                    "虚拟屏创建失败（需要 root）。" +
                        if (log.isNotBlank()) "\ndaemon 日志：$log" else ""
                )
            }
        return buildString {
            append("虚拟屏已创建\n").append(VirtualDisplayControl.fmt(i))
            append("\n起应用（默认隔离）：vdisplay launch package=<包名>")
            append("\n读界面：ui_dump display_id=${i.displayId}（这块屏有控件树）")
            append("\n点控件：ui_action click_text text=… display_id=${i.displayId}")
            append("\n改尺寸：vdisplay resize width=… height=…")
        }
    }

    private fun resize(rt: ToolRuntime, args: JSONObject): String {
        // peekDisplay 而不是 list()：resize 只要尺寸与 dpi，用不到 sfToken，
        // 而 list() 每次都会顺带算 token（缓存未命中 = 两次 dumpsys ~222ms）
        val cur = VirtualDisplayControl.peekAny(rt)
            ?: throw ToolError("当前没有虚拟屏，先 create")
        val w = args.optInt("width", cur.width)
        val h = args.optInt("height", cur.height)
        val dpi = args.optInt("dpi", cur.dpi.coerceAtLeast(160))
        val r = VirtualDisplayControl.resize(rt, w, h, dpi)
        if (!r.startsWith("ok")) throw ToolError("调整失败：$r")
        return "已调整虚拟屏尺寸 → ${w}x$h@${dpi}dpi（屏上的应用不会被关掉）\n$r"
    }

    private fun destroy(rt: ToolRuntime): String {
        val r = VirtualDisplayControl.destroy(rt)
        return if (r.ok) {
            "已关闭虚拟屏。屏上的应用一并结束，任务不会跑到主屏来；隔离设置已还原。"
        } else {
            "关闭失败：${r.message}"
        }
    }

    private fun list(rt: ToolRuntime): String {
        val all = VirtualDisplayControl.list(rt)
        if (all.isEmpty()) return "当前没有虚拟屏（daemon 心跳：${VirtualDisplayControl.status(rt) ?: "未运行"}）。"
        return buildString {
            append("当前 ${all.size} 块虚拟屏：\n")
            all.forEach { append(VirtualDisplayControl.fmt(it)).append('\n') }
            val iso = VirtualDisplayControl.isolatedList()
            append(if (iso.isEmpty()) "隔离：无" else "隔离中：${iso.joinToString(", ")}")
            append("\n这块屏支持 ui_dump / ui_find / click_text（有控件树），也能 screenshot。")
        }
    }

    private fun launch(rt: ToolRuntime, args: JSONObject): String {
        val pkg = args.optString("package").trim()
        if (pkg.isEmpty()) throw ToolError("launch 需要 package")
        // 同上：launch 只需要 displayId，不该为它付 token 的两次 dumpsys
        val d = VirtualDisplayControl.peekAny(rt)
            ?: throw ToolError("当前没有虚拟屏，先 create")
        val isolate = args.optBoolean("isolate", true)
        val err = VirtualDisplayControl.launchOnDisplay(rt, d.displayId, pkg, isolate)
        if (err != null) throw ToolError("在虚拟屏上启动 $pkg 失败：$err")
        /*
         * 轮询「该包在目标屏上已有 task」，出现即返回，最多 1.2 秒。
         *
         * 原来固定 Thread.sleep(1200)：launchOnDisplay 内部的 rescueToDisplay 已经
         * 检查过任务落点（没跑掉的包会立即返回），这里再盲等 1.2 秒纯属重复；
         * 而真跑掉的包 1.2 秒也不一定够。改成有信号就走，平均省 ~1 秒。
         */
        val deadline = System.currentTimeMillis() + 1200
        while (System.currentTimeMillis() < deadline) {
            if (VirtualDisplayControl.hasTaskOnDisplay(rt, d.displayId, pkg)) break
            Thread.sleep(150)
        }
        return buildString {
            append("已在虚拟屏 displayId=${d.displayId} 上启动 $pkg")
            if (isolate) {
                append("\n已隔离：禁通知 + 拒绝抢音频焦点（注意音频按应用管，主屏上同一个 app 也一并生效）")
            }
            append("\n读界面：ui_dump display_id=${d.displayId}")
        }
    }

    private fun isolate(rt: ToolRuntime, args: JSONObject): String {
        val pkg = args.optString("package").trim()
        if (pkg.isEmpty()) throw ToolError("isolate 需要 package")
        val on = args.optBoolean("on", true)
        val r = VirtualDisplayControl.setIsolation(rt, pkg, on)
        return if (r.ok) r.detail else "部分失败：\n${r.detail}"
    }
}