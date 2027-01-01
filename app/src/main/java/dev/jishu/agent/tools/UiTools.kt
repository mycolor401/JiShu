package dev.jishu.agent.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRiskPolicy
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import dev.jishu.agent.gui.A11yService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 无障碍 GUI 自动化工具 —— 机枢真正的差异化能力。
 * 注意：这些工具需要用户手动在系统设置里开启「机枢」的无障碍服务。
 */
class UiDumpTool : Tool {
    override val spec = ToolSpec(
        "ui_dump",
        """读取屏幕控件树，结构化输出：先列「能点什么」（带中心坐标），再列「屏上有哪些文字」。看屏幕的主要手段，操作前先 dump。
读不到（自绘界面：微信/游戏/Flutter/图片，dump 只有 1 个节点或空）时改用 ui_ocr 识别文字坐标，或 screenshot 看画面。""",
        objectSchema(
            mapOf(
                "max_nodes" to prop("integer", "最多节点数，默认 150"),
                "display_id" to prop("integer", "目标屏幕 id，默认主屏(0)。虚拟屏的 id 用 dumpsys display 查"),
                "raw" to prop("boolean", "返回未结构化的原始控件树（缩进层级完整）。默认 false 走结构化摘要"),
            ),
            emptyList(),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val svc = A11yService.instance
            ?: throw ToolError("无障碍服务未开启。请让用户在系统设置 → 无障碍 中开启「机枢」，或点 App 内的「开启无障碍」按钮。")
        val maxNodes = args.optInt("max_nodes", 150).coerceIn(20, 800)
        val dump = svc.dumpTreeOnDisplay(
            args.optInt("display_id", android.view.Display.DEFAULT_DISPLAY),
            maxNodes,
        )
        // raw=true 原样返回：排查「为什么没读到我以为在的控件」时，缩进层级本身是证据。
        if (args.optBoolean("raw", false)) return dump

        // 结构化：dumpTree 是「一行一节点 + 缩进」的线性文本，直接喂模型有两个问题——
        // 噪声大（几十行里真正要操作的目标只有几个），且分不清哪是操作目标哪是纯展示文字。
        // 注意这是纯文本重组，不额外读一次屏幕：parse 的是同一份 dump。
        val screen = dev.jishu.agent.core.parseUiTree(dump)
        // 解析不出节点（无障碍未连通 / 空屏 / 提示语）时原文更有诊断价值，别把提示语吞掉
        if (screen.nodes.isEmpty()) return dump
        return screen.digest(maxItems = 40) + "\n（要完整缩进层级的原始树，可传 raw=true）"
    }
}

class UiActionTool : Tool {
    override val spec = ToolSpec(
        "ui_action",
        "在当前屏幕执行界面动作（可跨应用）。",
        objectSchema(
            mapOf(
                "action" to prop(
                    "string", "动作类型",
                    listOf(
                        "click_text", "click_id", "click_desc", "tap", "long_press",
                        "swipe", "input", "back", "home", "recents", "notifications", "lock", "open_app"
                    )
                ),
                "text" to prop("string", "click_text / input（支持中文）的文本"),
                "view_id" to prop("string", "click_id 用，id 片段即可"),
                "desc" to prop("string", "click_desc 用"),
                "x" to prop("integer", "坐标 x"),
                "y" to prop("integer", "坐标 y"),
                "x2" to prop("integer", "滑动终点 x"),
                "y2" to prop("integer", "滑动终点 y"),
                "duration_ms" to prop("integer", "手势时长，默认 300"),
                "package" to prop("string", "open_app 的包名"),
                "display_id" to prop("integer", "目标屏幕 id，默认主屏(0)。虚拟屏也能读控件树，click_text/click_id 直接可用"),
                "auto_snapshot" to prop("boolean", "是否附新快照，默认 true；批量滑动可关"),
            ),
            listOf("action"),
        ),
        // spec 风险是兜底上限；实际分级按 action 走 riskFor（导航 MEDIUM、输入/点击 HIGH）
        Risk.HIGH,
    )

    override fun riskFor(args: JSONObject): Risk =
        ToolRiskPolicy.uiActionRisk(args.optString("action"))

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val displayId = args.optInt("display_id", android.view.Display.DEFAULT_DISPLAY)
        if (displayId != android.view.Display.DEFAULT_DISPLAY) {
            return runOnDisplay(displayId, args, rt)
        }
        val svc = A11yService.instance
            ?: throw ToolError("无障碍服务未开启，无法操作界面。请先开启「机枢」无障碍服务。")
        val action = args.optString("action").trim()
        val result = when (action) {
            "click_text" -> svc.clickByText(args.optString("text").ifBlank { throw ToolError("需要 text") })
            "click_id" -> svc.clickById(args.optString("view_id").ifBlank { throw ToolError("需要 view_id") })
            "click_desc" -> svc.clickByDesc(args.optString("desc").ifBlank { throw ToolError("需要 desc") })
            "tap" -> svc.tap(args.optDouble("x", -1.0).toFloat(), args.optDouble("y", -1.0).toFloat())
            "long_press" -> {
                val x = args.optDouble("x", -1.0).toFloat()
                val y = args.optDouble("y", -1.0).toFloat()
                svc.longPress(x, y, args.optLong("duration_ms", 800))
            }
            "swipe" -> svc.swipe(
                args.optDouble("x", 0.0).toFloat(),
                args.optDouble("y", 0.0).toFloat(),
                args.optDouble("x2", 0.0).toFloat(),
                args.optDouble("y2", 0.0).toFloat(),
                args.optLong("duration_ms", 300),
            )
            "input" -> svc.inputText(args.optString("text"))
            "back", "home", "recents", "notifications", "lock" -> svc.global(action)
            "open_app" -> svc.launchApp(args.optString("package").ifBlank { throw ToolError("需要 package") })
            else -> throw ToolError("未知 action：$action")
        }
        val autoSnap = args.optBoolean("auto_snapshot", true)
        if (!autoSnap) return result
        val snap = safeOrNull("ui.snapshot") {
            kotlinx.coroutines.delay(350)
            svc.dumpTree(60)
        }
        if (snap.isNullOrBlank()) return result
        return result + "\n\n【操作后界面快照，已自动读取】\n" + snap
    }

    /**
     * 非主屏操作。
     *
     * 现在虚拟屏是 PUBLIC VirtualDisplay，无障碍认可它是「有效显示」，
     * 所以 click_text / click_id / click_desc / input 这些**节点操作可以直接用**，
     * 比坐标点稳得多。tap / swipe / 键事件仍走 `input -d <displayId>`。
     */
    private suspend fun runOnDisplay(displayId: Int, args: JSONObject, rt: ToolRuntime): String {
        val svc = A11yService.instance
            ?: throw ToolError("无障碍服务未开启，无法操作界面。请先开启「机枢」无障碍服务。")
        val action = args.optString("action").trim()
        val d = displayId.toString()
        when (action) {
            "click_text" -> return svc.clickByTextOn(displayId, args.optString("text").ifBlank { throw ToolError("需要 text") })
            "click_id" -> return svc.clickByIdOn(displayId, args.optString("view_id").ifBlank { throw ToolError("需要 view_id") })
            "click_desc" -> return svc.clickByDescOn(displayId, args.optString("desc").ifBlank { throw ToolError("需要 desc") })
            "input" -> return svc.inputTextOn(displayId, args.optString("text"))
            "open_app" -> {
                val pkg = args.optString("package").trim().ifBlank { throw ToolError("需要 package") }
                val err = dev.jishu.agent.gui.VirtualDisplayControl.launchOnDisplay(rt, displayId, pkg)
                if (err != null) throw ToolError("在 displayId=$displayId 上启动 $pkg 失败：$err")
                return "已在 displayId=$displayId 上启动 $pkg"
            }
            "lock", "notifications" -> throw ToolError("$action 只能作用于主屏")
        }

        val out = when (action) {
            "tap" -> {
                val x = args.optDouble("x", -1.0).toInt()
                val y = args.optDouble("y", -1.0).toInt()
                if (x < 0 || y < 0) throw ToolError("tap 需要 x / y")
                rt.shell("input -d $d tap $x $y", true, 30, null)
            }
            "long_press" -> {
                val x = args.optDouble("x", -1.0).toInt()
                val y = args.optDouble("y", -1.0).toInt()
                if (x < 0 || y < 0) throw ToolError("long_press 需要 x / y")
                rt.shell("input -d $d swipe $x $y $x $y ${args.optLong("duration_ms", 800)}", true, 30, null)
            }
            "swipe" -> rt.shell(
                "input -d $d swipe ${args.optDouble("x", 0.0).toInt()} ${args.optDouble("y", 0.0).toInt()} " +
                    "${args.optDouble("x2", 0.0).toInt()} ${args.optDouble("y2", 0.0).toInt()} " +
                    "${args.optLong("duration_ms", 300)}",
                true, 30, null,
            )
            "back", "home", "recents" -> rt.shell(
                "input -d $d keyevent " + when (action) {
                    "back" -> "4"
                    "home" -> "3"
                    else -> "187"
                },
                true, 30, null,
            )
            else -> throw ToolError("未知 action：$action")
        }
        val err = out.stderr.trim()
        if (out.code != 0 || err.isNotEmpty()) {
            throw ToolError("在 displayId=$displayId 上执行 $action 失败：${err.ifBlank { out.stdout }}")
        }
        return "已在 displayId=$displayId 上执行 $action"
    }
}

/**
 * 截图：把「看到的画面」真正交给模型，而不是只给一堆坐标。
 *
 * 这是 ui_dump 的补充 —— 自绘界面（游戏、Flutter/Unity、视频、验证码、图表）
 * 在控件树里可能是空的，但人眼一看就懂。截图走无障碍 takeScreenshot，
 * 免 root；不可用时退回 screencap。
 */
class ScreenshotTool : Tool {
    override val spec = ToolSpec(
        "screenshot",
        """截图交给模型。需该模型支持图片输入，否则图片被忽略、改用 ui_dump 或 ui_ocr。with_nodes=true 附控件树摘要。
只能看不能点的场景（纯文本模型 / 要在自绘界面上按文字定位）用 ui_ocr，它返回文字 + 中心坐标。""",
        objectSchema(
            mapOf(
                "with_nodes" to prop("boolean", "同时返回控件树摘要，默认 false"),
                "grid" to prop("boolean", "叠加坐标网格，默认 true"),
                "display_id" to prop("integer", "目标屏幕 id，默认主屏(0)。虚拟屏的 id 用 dumpsys display 查"),
            ),
            emptyList(),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val displayId = args.optInt("display_id", android.view.Display.DEFAULT_DISPLAY)
        val dir = File(rt.filesDir, "shots").apply { mkdirs() }
        // 只留最近 12 张，截图会很快把磁盘占满
        runCatching {
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach { it.delete() }
        }.onFailure { Safe.warn("shot.cleanup", it) }
        val f = File(dir, "shot_${System.currentTimeMillis()}.png")
        var how = "无障碍截图"
        var ok = false

        /*
         * 我们自己的虚拟屏：**先走 daemon 直出**。
         *
         * 原来的顺序是 a11y → screencap(SF token)，完全没用上 daemon。
         * 而 daemon 已经在 ImageReader 上持有这块屏的帧，导出裸 RGBA 只要 30~46ms；
         * a11y 的 takeScreenshot 在部分 ROM 上时灵时不灵，screencap 实测 ~350ms
         * 还要额外跑 dumpsys。模型连着截几屏时这个差距是决定性的。
         *
         * 判「是不是我们的屏」用 peekDisplay（只读心跳文件，毫秒级），
         * 不能用 list() —— 那个会顺带算 sfToken，缓存未命中时白付两次 dumpsys ~222ms，
         * 而 daemon 直出这条路径根本不需要 token。
         */
        if (displayId != android.view.Display.DEFAULT_DISPLAY) {
            val ours = safeOrNull("shot.peekDisplay") {
                dev.jishu.agent.gui.VirtualDisplayControl.peekDisplay(rt, displayId)
            }
            if (ours != null) {
                /*
                 * scale 必须是 1（原尺寸），不能为了省流量降到 2。
                 *
                 * 下面的 withGrid 把网格数字标成「屏幕坐标」，供 click_xy 直接用；
                 * 它按图片自身尺寸推比例。若图是半尺寸，标注的数字就全是真实坐标的一半，
                 * 模型照着点会全部偏到左上角 —— 比慢 100ms 严重得多。
                 */
                val hit = safeOrNull("shot.daemon") {
                    dev.jishu.agent.gui.VirtualDisplayControl.snapshotToPng(rt, f, scale = 1) != null
                }
                if (hit != null && f.length() > 0L) {
                    how = "daemon 直出"
                    ok = true
                }
            }
        }

        if (!ok) {
            ok = safe("shot.a11y", false) { A11yService.instance?.captureScreen(f, displayId) == true }
        }

        // 虚拟屏：无障碍 takeScreenshot 时灵时不灵（部分 ROM 不经 a11y 通道取图），
        // 回退到 screencap，但 -d 必须传 SurfaceFlinger display token，不是 Android displayId。
        // 注：早期的注释写"系统没为该屏注册 observer"，那是 overlay 屏的事实，
        // 现在的 PUBLIC VirtualDisplay 是被 a11y 认可的（"2 valid displays: 0, 69"）。
        // token 走 VirtualDisplayControl 的 30 秒缓存：这里原先自己抄了一份 sfTokenOf，
        // 两次 dumpsys（96KB + 389KB）每次截图白付 ~222ms。
        if (!ok && displayId != android.view.Display.DEFAULT_DISPLAY) {
            val token = safeOrNull("shot.sfToken") {
                dev.jishu.agent.gui.VirtualDisplayControl.tokenFor(rt, displayId)
            }
                ?: throw ToolError(
                    "截取 displayId=$displayId 失败：无障碍未返回图像，且没能从 dumpsys SurfaceFlinger " +
                        "找到该屏的截图 token（先用 vdisplay list 确认屏还在）。"
                )
            how = "screencap(SF token)"
            val out = safeOrNull("shot.screencapDisplay") {
                rt.shell("screencap -d $token -p ${f.absolutePath} && chmod 666 ${f.absolutePath}", true, 30, null)
            }
            ok = out != null && out.code == 0 && f.length() > 0L
        }
        if (!ok) {
            how = "screencap(root)"
            val out = safeOrNull("shot.screencapRoot") {
                rt.shell("screencap -p ${f.absolutePath} && chmod 666 ${f.absolutePath}", true, 25, null)
            }
            ok = out != null && out.code == 0 && f.length() > 0L
        }
        if (!ok) {
            how = "screencap(app)"
            val out = safeOrNull("shot.screencapApp") {
                rt.shell("screencap -p ${f.absolutePath} && chmod 666 ${f.absolutePath}", false, 25, null)
            }
            ok = out != null && out.code == 0 && f.length() > 0L
        }
        if (!ok) {
            throw ToolError("截图失败：无障碍服务未开启，screencap 也没有权限。可以改用 ui_dump 读控件树，或让用户开启无障碍/root。")
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val screenW = bounds.outWidth
        val screenH = bounds.outHeight

        // 叠网格：模型对着数字点，比它自己按比例估算可靠得多。
        // 网格标注的是「屏幕坐标」，即使图片被缩小，数字仍然是可直接用的真实坐标。
        var target = f
        var gridNote = ""
        if (args.optBoolean("grid", true)) {
            val g = safeOrNull("shot.grid") { withGrid(f, screenW, screenH) }
            if (g != null) {
                target = g
                gridNote = "已叠加 ${GRID_STEP}px 网格（网格数字=屏幕坐标，可直接用于 click_xy）。\n"
            }
        }

        // 交给引擎，作为图片插进下一轮消息
        val list = rt.outImages
        if (list.size < 3) list.add(target.absolutePath)

        val sb = StringBuilder("已截屏（$how，${screenW}x${screenH}）。${gridNote}画面已作为图片附在下一轮消息中。\n文件：${target.absolutePath}")
        if (args.optBoolean("with_nodes", false)) {
            val nodes = safeOrNull("shot.nodes") { A11yService.instance?.dumpTree(60) }
            if (!nodes.isNullOrBlank()) sb.append("\n\n控件树摘要：\n").append(nodes.take(3000))
        }
        if (list.size >= 3) sb.append("\n（本轮截图已达 3 张上限，后续截图不再附图，请先用 ui_dump 缩小范围。）")
        sb.toString()
    }

    /** 网格步长（屏幕像素）。200 在 1080p 宽屏上大约 5 列，足够定位又不糊住内容。 */
    private val GRID_STEP = 200

    // 早先这里复制了一份 sfTokenOf（dumpsys display + dumpsys SurfaceFlinger → 按名字配 token），
    // 与 VirtualDisplayControl.sfTokenOf 逐字相同，且没有缓存。现在统一走
    // VirtualDisplayControl.tokenFor(rt, displayId)（30 秒缓存），这里不再保留第二份实现。

    /**
     * 在截图副本上叠加坐标网格，返回新文件。
     * 先按长边 1280 缩放（省 token），再按「屏幕坐标 → 缩放坐标」的比例画线，
     * 文字直接写屏幕坐标值。
     */
    private fun withGrid(src: File, screenW: Int, screenH: Int): File? {
        if (screenW <= 0 || screenH <= 0) return null
        val bmp0 = BitmapFactory.decodeFile(src.absolutePath) ?: return null
        val scale = minOf(1f, 1280f / maxOf(bmp0.width, bmp0.height))
        val w = (bmp0.width * scale).toInt().coerceAtLeast(1)
        val h = (bmp0.height * scale).toInt().coerceAtLeast(1)
        val base = if (scale < 1f) Bitmap.createScaledBitmap(bmp0, w, h, true) else bmp0
        val out = base.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val c = Canvas(out)

        val line = Paint().apply {
            color = Color.argb(120, 255, 59, 48)
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }
        val labelBg = Paint().apply { color = Color.argb(150, 0, 0, 0) }
        val label = Paint().apply {
            color = Color.WHITE
            textSize = 11f * (if (w > 700) 1.4f else 1f)
            isAntiAlias = true
        }
        val pad = 2f

        var sx = GRID_STEP
        while (sx < screenW) {
            val px = sx * scale
            c.drawLine(px, 0f, px, h.toFloat(), line)
            val t = sx.toString()
            c.drawRect(px + pad, pad, px + pad + label.measureText(t) + pad * 2, pad + label.textSize + pad, labelBg)
            c.drawText(t, px + pad * 2, pad + label.textSize, label)
            sx += GRID_STEP
        }
        var sy = GRID_STEP
        while (sy < screenH) {
            val py = sy * scale
            c.drawLine(0f, py, w.toFloat(), py, line)
            val t = sy.toString()
            c.drawRect(pad, py + pad, pad + label.measureText(t) + pad * 2, py + pad + label.textSize + pad, labelBg)
            c.drawText(t, pad * 2, py + pad + label.textSize, label)
            sy += GRID_STEP
        }
        // 左下角画原点，方便模型校准方向
        val origin = "(0,0)"
        c.drawRect(pad, h - label.textSize - pad * 3, pad + label.measureText(origin) + pad * 2, h - pad, labelBg)
        c.drawText(origin, pad * 2, h - pad * 2, label)

        if (base !== bmp0) base.recycle()
        val dst = File(src.parentFile, src.nameWithoutExtension + "_grid.jpg")
        val ok = runCatching {
            dst.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        }.onFailure { Safe.warn("ui.grid.save:${dst.name}", it) }.isSuccess
        out.recycle()
        return if (ok && dst.length() > 0) dst else null
    }
}

/**
 * 定向查找控件：模型知道要找什么时用它，比 ui_dump 拉全树省一个数量级的 token。
 */
class UiFindTool : Tool {
    override val spec = ToolSpec(
        "ui_find",
        """按条件查控件，返回文本/id/描述/中心坐标。比 ui_dump 省，优先用；三条件至少给一个，命中任意即匹配。""",
        objectSchema(
            mapOf(
                "text" to prop("string", "显示文本（包含匹配，忽略大小写）"),
                "view_id" to prop("string", "资源 id 片段，如 btn_send"),
                "desc" to prop("string", "contentDescription（包含匹配）"),
                "all" to prop("boolean", "true 返回全部（最多 10 个），默认只返回第一个"),
                "limit" to prop("integer", "all=true 时上限，默认 10"),
                "display_id" to prop("integer", "目标屏幕 id，默认主屏(0)。查虚拟屏必须传它"),
            ),
            emptyList(),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val svc = A11yService.instance
            ?: throw ToolError("无障碍服务未开启，无法查找控件。请让用户开启「机枢」无障碍服务。")
        val text = args.optString("text").trim()
        val id = args.optString("view_id").trim()
        val desc = args.optString("desc").trim()
        if (text.isEmpty() && id.isEmpty() && desc.isEmpty()) {
            throw ToolError("text / view_id / desc 至少要给一个")
        }
        val all = args.optBoolean("all", false)
        val limit = if (all) args.optInt("limit", 10).coerceIn(1, 40) else 1
        // 之前这里固定走 findNodes()（只读 rootInActiveWindow=主屏），
        // 于是查虚拟屏永远返回「未找到」——A11yService 早就加了 findNodesOn()，只是没接上。
        val displayId = args.optInt("display_id", android.view.Display.DEFAULT_DISPLAY)
        val hits = svc.findNodesOn(displayId, text, id, desc, limit)
        if (hits.isEmpty()) {
            val what = listOfNotNull(
                text.takeIf { it.isNotEmpty() }?.let { "text「$it」" },
                id.takeIf { it.isNotEmpty() }?.let { "id「$it」" },
                desc.takeIf { it.isNotEmpty() }?.let { "desc「$it」" },
            ).joinToString(" / ")
            return "未找到匹配 $what 的控件（displayId=$displayId，当前包：${svc.currentWindowPackage()}）。" +
                    "可以换关键词、或用 ui_dump display_id=$displayId 看完整结构。"
        }
        val sb = StringBuilder("找到 ${hits.size} 个匹配（displayId=$displayId）：\n")
        hits.forEachIndexed { i, h -> sb.append(i + 1).append(". ").append(h).append('\n') }
        return sb.toString().trimEnd()
    }
}

/**
 * 无障碍状态自检：让模型先知道"能不能操作界面"，而不是撞墙报错。
 */
class UiStatusTool : Tool {
    override val spec = ToolSpec(
        "ui_status",
        """检查无障碍服务状态（启用/连接/当前窗口包名）。ui_* 报错先查这个；没开就用 ui_guide。""",
        objectSchema(emptyMap(), emptyList()),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val st = A11yService.state(rt.appCtx)
        val enabled = st != A11yService.State.OFF
        val svc = A11yService.instance
        val sb = StringBuilder()
        sb.append("无障碍服务系统启用：").append(if (enabled) "是" else "否").append('\n')
        sb.append("无障碍服务已连接：").append(if (svc != null) "是" else "否").append('\n')
        if (svc != null) {
            sb.append("当前窗口包名：").append(svc.currentWindowPackage()).append('\n')
            val n = safeOrNull("ui.status.probe") { svc.findNodes("", "", "", 1) }
            sb.append("可读取窗口内容：").append(if (n != null) "是" else "否（自绘界面可改用 screenshot）").append('\n')
        }
        if (!enabled) {
            sb.append("\n结论：无障碍未启用，ui_dump / ui_action / ui_find 全部不可用。应先调 ui_guide 让用户开启。")
        } else if (svc == null) {
            sb.append("\n结论：系统已启用但服务未连接（可能刚开启或被杀），可请用户重启无障碍开关，或稍等再试。")
        } else {
            sb.append("\n结论：可以正常操作界面。")
        }
        return sb.toString().trimEnd()
    }
}

/**
 * 引导开启无障碍：直接跳到系统无障碍设置页，省掉用户自己翻菜单。
 */
class UiGuideTool : Tool {
    override val spec = ToolSpec(
        "ui_guide",
        """跳到系统无障碍设置页，引导用户开启「机枢」无障碍。跳转后告诉用户点哪里。""",
        objectSchema(emptyMap(), emptyList()),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val ctx = rt.appCtx
        val ok = safe("ui.guide.start", false) {
            val i = android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            true
        }
        if (!ok) {
            return "无法自动跳转设置页（系统限制）。请用户手动打开：设置 → 无障碍 → 已下载的应用 → 机枢 → 开启。"
        }
        return "已跳转到系统「无障碍」设置页。请提示用户：在「已下载的应用 / 已安装的服务」里找到「机枢」并打开开关，" +
                "系统可能会弹权限确认，确认即可。开启后回来说一声，我再继续。"
    }
}
