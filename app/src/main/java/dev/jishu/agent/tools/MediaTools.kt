package dev.jishu.agent.tools

import android.content.Context
import dev.jishu.agent.core.CapsuleBus
import dev.jishu.agent.core.MediaError
import dev.jishu.agent.core.MediaGen
import dev.jishu.agent.core.MediaStage
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 生图工具。
 *
 * 产出分两部分：
 *  1. 落一张真文件到 /sdcard/Pictures/JiShu（用户能在相册里直接看到、能转发）；
 *  2. 把路径塞进 rt.outImages —— 引擎会把它作为一条 USER 消息的图片插进上下文，
 *     视觉模型因此能「看见自己画了什么」，下一轮就能据此改图，不必用户再描述。
 *
 * 第 2 点很关键：只返回路径字符串的话，模型自己无法验证结果，只能盲改。
 */
class ImageGenTool(private val ctx: Context, private val prefs: Prefs) : Tool {

    override val spec = ToolSpec(
        name = "image_gen",
        description = """用配置好的生图模型画一张图，落盘到相册并返回路径。
用来做：插画、封面、海报、图标、示意图、照片风格图。不能写字很准（生图模型画文字常出错）。
返回：文件路径 + 尺寸。图片会同时加入你的上下文，你能看到生成结果。""",
        schema = objectSchema(
            props = mapOf(
                "prompt" to prop("string", "画面描述。写清主体、风格、构图、光线、色调；英文效果通常更好"),
                "size" to prop("string", "尺寸，如 1024x1024 / 1024x1792（竖）/ 1792x1024（横）。留空用默认"),
            ),
            required = listOf("prompt"),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val prompt = args.optString("prompt").trim()
        if (prompt.isBlank()) throw ToolError("prompt 不能为空")
        val cfg = prefs.imageCfg
        if (!cfg.ready) {
            throw ToolError(
                "生图未配置（${cfg.missing()}）。请到 设置 → 生图与生视频 里填好 provider、API Key 与模型名。" +
                    "推荐：智谱 cogview-3-flash（免费额度）、阿里百炼 wanx2.1-t2i-turbo、火山 doubao-seedream。"
            )
        }
        val size = args.optString("size").takeIf { it.isNotBlank() }

        val wasCapsule = CapsuleBus.state().active
        if (!wasCapsule) CapsuleBus.begin("机枢正在生图", prompt.take(30))

        val bytes = try {
            MediaGen.image(cfg, prompt, size) { st ->
                // 同一阶段的重复回报（轮询每几秒一次）= 同一步的进展，只改秒数不新增行；
                // 换了阶段（提交 → 等待 → 下载）才推进到新的一步，并把上一步收成完成。
                val stepName = st.label
                if (!CapsuleBus.updateStepDetail(stepName, stageDetail(st)))
                    CapsuleBus.advanceStep(stepName, stageDetail(st))
            }
        } catch (e: MediaError) {
            throw ToolError(e.message ?: "生图失败")
        } finally {
            if (!wasCapsule) CapsuleBus.end()
        }

        val dir = File(prefs.mediaSaveRoot, "Pictures/JiShu").absolutePath
        val f = MediaGen.save(bytes, dir, "img", extOf(bytes))
        MediaGen.scan(ctx, f)
        // 塞进上下文，让模型能看见自己画的结果（视觉模型才有效）
        rt.outImages.add(f.absolutePath)

        val dim = MediaGen.imageSizeOf(f)
        buildString {
            appendLine("已生成图片：${f.absolutePath}")
            appendLine("体积：${f.length() / 1024}KB${if (dim != null) " · 尺寸：${dim.first}x${dim.second}" else ""}")
            append("模型：${cfg.provider} / ${cfg.model}。这张图我已经能看到，需要改就说要改哪里。")
        }
    }

    private fun extOf(b: ByteArray): String = when {
        b.size > 3 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "png"
        b.size > 3 && b[0] == 'R'.code.toByte() -> "webp"
        b.size > 3 && b[0] == 'G'.code.toByte() -> "gif"
        else -> "jpg"
    }
}

/**
 * 生视频工具。
 *
 * 视频生成是分钟级任务：提交 → 轮询 → 下载。这三段都通过 [stage] 回调刷悬浮胶囊，
 * 用户切到别的 App 也能从胶囊上看到「生成中 45s」，不必回来盯着。
 */
class VideoGenTool(private val ctx: Context, private val prefs: Prefs) : Tool {

    override val spec = ToolSpec(
        name = "video_gen",
        description = """用配置好的视频模型生成一段短视频，落盘到相册并返回路径。
耗时通常 1–5 分钟（提交后轮询，期间可继续做别的事）。
给了 image_path 时按「首帧图」生成（图生视频），否则是纯文生视频。
返回：文件路径 + 体积。注意：视频无法加入你的上下文，你看不到画面内容。""",
        schema = objectSchema(
            props = mapOf(
                "prompt" to prop("string", "画面与运镜描述：主体、动作、场景、镜头运动（推/拉/摇/环绕）"),
                "image_path" to prop("string", "可选，首帧图本地路径（如刚 image_gen 出来的路径）。给了就走图生视频"),
                "duration" to prop("integer", "时长秒数，仅部分模型支持，默认 5，范围 2–10"),
                "size" to prop("string", "分辨率，如 1280x720。留空用默认"),
            ),
            required = listOf("prompt"),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val prompt = args.optString("prompt").trim()
        if (prompt.isBlank()) throw ToolError("prompt 不能为空")
        val cfg = prefs.videoCfg
        if (!cfg.ready) {
            throw ToolError(
                "生视频未配置（${cfg.missing()}）。请到 设置 → 生图与生视频 → 视频 里填好。" +
                    "推荐：智谱 cogvideox-flash（价格低）、阿里百炼 wan2.5-t2v-preview、火山 doubao-seedance。"
            )
        }
        val img = args.optString("image_path").trim().takeIf { it.isNotBlank() }
        if (img != null && !File(img).isFile) throw ToolError("首帧图不存在：$img")
        val duration = args.optInt("duration", 5).coerceIn(2, 10)
        val size = args.optString("size").takeIf { it.isNotBlank() }

        val wasCapsule = CapsuleBus.state().active
        if (!wasCapsule) CapsuleBus.begin("机枢正在生视频", prompt.take(30))

        val bytes = try {
            MediaGen.video(cfg, prompt, img, duration, size) { st ->
                val stepName = st.label
                if (!CapsuleBus.updateStepDetail(stepName, stageDetail(st)))
                    CapsuleBus.advanceStep(stepName, stageDetail(st))
            }
        } catch (e: MediaError) {
            throw ToolError(e.message ?: "生视频失败")
        } finally {
            if (!wasCapsule) CapsuleBus.end()
        }

        val dir = File(prefs.mediaSaveRoot, "Movies/JiShu").absolutePath
        val f = MediaGen.save(bytes, dir, "video", "mp4")
        MediaGen.scan(ctx, f)
        "已生成视频：${f.absolutePath}\n体积：${f.length() / 1024}KB · 时长约 ${duration}s · 模型：${cfg.provider} / ${cfg.model}\n" +
            "（视频内容我看不到，需要确认画面请让用户看完告诉我，或抽帧后再用 read 看）"
    }
}

/**
 * 阶段快照 → 步骤行右侧明细。
 *
 * 只有「等待生成」这类轮询阶段带秒数；提交/下载是一次性的一枪，留空让卡片
 * 在完成后统一显示真实耗时，比中途硬塞一个 0s 更准确。
 */
private fun stageDetail(st: MediaStage): String =
    if (st.waitedSec > 0) "${st.waitedSec}s" else ""
