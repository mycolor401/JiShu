package dev.jishu.agent.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.jishu.agent.core.OcrLine
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.bestOcrMatch
import dev.jishu.agent.core.sortOcrLines
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import dev.jishu.agent.gui.A11yService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 屏幕文字识别（OCR）—— ui_dump 的兜底手段。
 *
 * 为什么需要它：微信、游戏、Flutter/Unity、纯图片界面这些「自绘」页面，
 * 无障碍控件树是空的（dump 只有一个节点甚至读不到），之前只能靠截图 + 人眼
 * 估算坐标去点，上一轮就因此误点过。OCR 能把屏幕上的字读出来并给出像素包围盒，
 * 于是「按文字定位并点击」在任何界面上都可用，不依赖控件树。
 *
 * 实现走 ML Kit 中文文字识别（模型打进 APK，离线可用，不依赖 GMS 下载）。
 * 输出分两块：
 *  1. 文字行清单（每行带中心坐标，按从上到下排序）——模型据此判断界面内容；
 *  2. 传了 find 时，给出最匹配那一行的中心坐标，直接用于 ui_action tap。
 *
 * 只读工具（截屏 + 本地识别），不需审批。
 */
class UiOcrTool : Tool {
    override val spec = ToolSpec(
        "ui_ocr",
        """识别屏幕上的文字并给出坐标（OCR）。ui_dump 读不到控件树的自绘界面（微信/游戏/Flutter/图片）用它。
返回文字行 + 每行中心坐标；传 find 则额外给出最匹配那行的中心坐标供 ui_action tap。""",
        objectSchema(
            mapOf(
                "find" to prop("string", "要找的文字（包含匹配，忽略大小写）：返回最匹配那行的中心坐标"),
                "display_id" to prop("integer", "目标屏幕 id，默认主屏(0)"),
                "max_lines" to prop("integer", "最多返回多少行文字，默认 40"),
            ),
            emptyList(),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val displayId = args.optInt("display_id", android.view.Display.DEFAULT_DISPLAY)
        val find = args.optString("find").trim()
        val maxLines = args.optInt("max_lines", 40).coerceIn(5, 120)

        // 截屏：与 screenshot 工具同一套回退链（无障碍 → root screencap → app screencap）。
        // 这里不叠网格（网格会干扰 OCR 自己的文字识别）。
        val dir = File(rt.filesDir, "shots").apply { mkdirs() }
        val f = File(dir, "ocr_${System.currentTimeMillis()}.png")
        var ok = safe("ocr.a11y", false) { A11yService.instance?.captureScreen(f, displayId) == true }
        if (!ok) {
            val out = safeOrNull("ocr.screencapRoot") {
                rt.shell("screencap -p ${f.absolutePath} && chmod 666 ${f.absolutePath}", true, 25, null)
            }
            ok = out != null && out.code == 0 && f.length() > 0L
        }
        if (!ok) {
            val out = safeOrNull("ocr.screencapApp") {
                rt.shell("screencap -p ${f.absolutePath} && chmod 666 ${f.absolutePath}", false, 25, null)
            }
            ok = out != null && out.code == 0 && f.length() > 0L
        }
        if (!ok || f.length() == 0L) {
            throw ToolError("OCR 截屏失败：无障碍未开启且 screencap 无权限。可改用 ui_dump 或 screenshot。")
        }

        val bmp = BitmapFactory.decodeFile(f.absolutePath)
            ?: throw ToolError("OCR 截屏解码失败：${f.absolutePath}")
        // 识别完就删：这些截图只是 OCR 的中转，不进 outImages、也不该占空间
        // 宽高必须在 recycle 之前取出来：后面拼提示语还要用（recycle 后读会拿到 0）
        val screenW = bmp.width
        val screenH = bmp.height
        val text = try {
            recognize(bmp)
        } finally {
            runCatching { bmp.recycle() }
            runCatching { f.delete() }
        }

        // 收集文字行：ML Kit 的 block → line 结构里 line 自带 boundingBox。
        // 排序与匹配走 core/OcrMatch.kt 的纯函数（有单测）——坐标错了就是点歪，
        // 不能靠「运行时看着对」。
        val raw = ArrayList<OcrLine>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val t = line.text.trim()
                if (t.isEmpty()) continue
                val b = line.boundingBox ?: continue
                raw.add(OcrLine(t, b.centerX(), b.centerY()))
            }
        }
        val hits = sortOcrLines(raw)

        val sb = StringBuilder()
        if (hits.isEmpty()) {
            sb.append("屏幕上没有识别到文字（屏幕可能全图/纯色，或文字过小）。可改用 screenshot 看画面。")
        } else {
            sb.append("识别到 ${hits.size} 行文字（屏幕 ${screenW}x${screenH}，中心坐标为屏幕坐标）：\n")
            hits.take(maxLines).forEach { h ->
                sb.append("  \"").append(h.text.replace("\n", " ")).append("\" @(")
                    .append(h.cx).append(",").append(h.cy).append(")\n")
            }
            if (hits.size > maxLines) sb.append("  …（还有 ${hits.size - maxLines} 行，可传 max_lines 调大）\n")
        }

        if (find.isNotEmpty()) {
            val best = bestOcrMatch(hits, find)
            if (best != null) {
                sb.append("\n最匹配「").append(find).append("」：").append(best.text)
                    .append(" → 中心坐标 (").append(best.cx).append(",").append(best.cy).append(")")
                    .append("，可直接 ui_action tap {\"action\":\"tap\",\"x\":").append(best.cx)
                    .append(",\"y\":").append(best.cy).append("}")
            } else {
                sb.append("\n没找到含「").append(find).append("」的文字行。")
            }
        }
        sb.toString().trimEnd()
    }

    private suspend fun recognize(bmp: Bitmap): com.google.mlkit.vision.text.Text =
        suspendCancellableCoroutine { cont ->
            // 每个 client 用完即关：OCR 是低频操作，没必要常驻一个 recognizer 占着模型
            val rec = com.google.mlkit.vision.text.TextRecognition
                .getClient(com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build())
            // InputImage 在 common 包（不在 text 下）——第一次写错过，编译报 Unresolved
            val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
            rec.process(image)
                .addOnSuccessListener { t ->
                    runCatching { rec.close() }
                    if (cont.isActive) cont.resume(t)
                }
                .addOnFailureListener { e ->
                    runCatching { rec.close() }
                    if (cont.isActive) cont.resumeWithException(e)
                }
        }
}