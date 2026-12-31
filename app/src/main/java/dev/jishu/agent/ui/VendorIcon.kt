package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.Endpoints
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 厂商品牌头像：按各家官方标志的形态矢量自绘（鲸鱼/星芒/火花/波形/结绳等），
 * 不下载、不嵌入 logo 素材文件，不联网加载：纯 Canvas 绘制、离线可用、
 * 列表滚动零位图开销。认不出的厂商回落品牌色块 + 首字。
 */
@Composable
fun VendorIcon(preset: Endpoints.VendorPreset, size: Dp = 40.dp) {
    VendorMark(brandOf(preset.label, preset.baseUrl), preset.glyph.ifBlank { preset.label.take(1) }, preset.brandColor, size)
}

@Composable
fun VendorIcon(glyph: String, colorArgb: Long, size: Dp = 40.dp) {
    // 旧调用点（登录卡等）只有字形：按字形猜品牌，猜不到走色块
    val brand = when (glyph) {
        "OR" -> Brand.OpenRouter
        "O" -> Brand.OpenAi
        else -> Brand.Generic
    }
    VendorMark(brand, glyph, colorArgb, size)
}

private enum class Brand {
    DeepSeek, Qwen, Glm, Kimi, MiniMax, Doubao, Step, Silicon,
    Gemini, OpenRouter, Grok, OpenAi, Anthropic, Ollama, Vllm, Generic,
}

private fun brandOf(label: String, baseUrl: String): Brand {
    val s = (label + " " + baseUrl).lowercase()
    return when {
        "deepseek" in s -> Brand.DeepSeek
        "通义" in s || "dashscope" in s || "qwen" in s -> Brand.Qwen
        "智谱" in s || "glm" in s || "bigmodel" in s -> Brand.Glm
        "kimi" in s || "moonshot" in s -> Brand.Kimi
        "minimax" in s -> Brand.MiniMax
        "豆包" in s || "volces" in s -> Brand.Doubao
        "阶跃" in s || "stepfun" in s -> Brand.Step
        "硅基" in s || "siliconflow" in s -> Brand.Silicon
        "gemini" in s || "generativelanguage" in s -> Brand.Gemini
        "openrouter" in s -> Brand.OpenRouter
        "grok" in s || "x.ai" in s -> Brand.Grok
        "anthropic" in s -> Brand.Anthropic
        "openai" in s || "chatgpt" in s -> Brand.OpenAi
        "ollama" in s -> Brand.Ollama
        "vllm" in s -> Brand.Vllm
        else -> Brand.Generic
    }
}

/** 各品牌头像底色：官方标志多为白/浅底 + 彩色标志，黑标厂商用黑底。 */
private fun brandBg(brand: Brand, fallback: Long): Color = when (brand) {
    Brand.DeepSeek, Brand.Gemini, Brand.Ollama -> Color.White
    Brand.Anthropic -> Color(0xFFF0EEE6)
    Brand.Kimi, Brand.Grok, Brand.OpenAi -> Color(0xFF0D0D0D)
    Brand.OpenRouter -> Color(0xFF1C1C22)
    Brand.Generic -> Color(fallback)
    else -> Color(fallback)
}

@Composable
private fun VendorMark(brand: Brand, glyph: String, colorArgb: Long, size: Dp) {
    Box(
        Modifier
            .size(size)
            .clip(scaledShape(10.dp))
            .background(brandBg(brand, colorArgb))
            .border(
                1.dp,
                // 黑底品牌在深色卡面上靠白描边分界，白底靠黑描边
                if (brand in setOf(Brand.Kimi, Brand.Grok, Brand.OpenAi, Brand.OpenRouter))
                    Color.White.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.08f),
                scaledShape(10.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (brand == Brand.Generic) {
            Text(
                glyph.take(2),
                color = Color.White,
                fontSize = if (glyph.length > 1) 14.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        } else {
            Canvas(Modifier.size(size)) { drawBrand(brand) }
        }
    }
}

/** 归一化坐标：x/y 都是 0..1，u = 边长。 */
private fun DrawScope.p(x: Float, y: Float) = Offset(x * size.width, y * size.height)

private fun DrawScope.line(a: Offset, b: Offset, color: Color, w: Float) =
    drawLine(color, a, b, strokeWidth = w * size.width, cap = StrokeCap.Round)

private fun DrawScope.drawBrand(brand: Brand) {
    val u = size.width
    when (brand) {
        Brand.DeepSeek -> {
            // 蓝鲸：圆润身体 + 上翘尾巴 + 白眼
            val blue = Color(0xFF4D6BFE)
            val body = Path().apply {
                moveTo(0.16f * u, 0.58f * u)
                cubicTo(0.18f * u, 0.38f * u, 0.38f * u, 0.28f * u, 0.56f * u, 0.32f * u)
                cubicTo(0.66f * u, 0.34f * u, 0.72f * u, 0.28f * u, 0.78f * u, 0.20f * u)
                cubicTo(0.84f * u, 0.30f * u, 0.86f * u, 0.42f * u, 0.82f * u, 0.52f * u)
                cubicTo(0.78f * u, 0.68f * u, 0.62f * u, 0.78f * u, 0.44f * u, 0.78f * u)
                cubicTo(0.28f * u, 0.78f * u, 0.14f * u, 0.70f * u, 0.16f * u, 0.58f * u)
                close()
            }
            drawPath(body, blue)
            drawCircle(Color.White, 0.045f * u, p(0.34f, 0.50f))
            // 腹部弧线
            val belly = Path().apply {
                moveTo(0.24f * u, 0.66f * u)
                quadraticTo(0.48f * u, 0.76f * u, 0.70f * u, 0.62f * u)
            }
            drawPath(belly, Color.White.copy(alpha = 0.85f), style = Stroke(0.035f * u, cap = StrokeCap.Round))
        }
        Brand.Anthropic -> {
            // 橙色星芒：中心向外放射的粗短线
            val orange = Color(0xFFD97757)
            val c = p(0.5f, 0.5f)
            for (i in 0 until 12) {
                val a = (i * 30.0 - 90.0) * PI / 180.0
                val inner = if (i % 2 == 0) 0.10f else 0.14f
                val outer = if (i % 2 == 0) 0.34f else 0.27f
                line(
                    Offset(c.x + (cos(a) * inner * u).toFloat(), c.y + (sin(a) * inner * u).toFloat()),
                    Offset(c.x + (cos(a) * outer * u).toFloat(), c.y + (sin(a) * outer * u).toFloat()),
                    orange, 0.075f,
                )
            }
        }
        Brand.Gemini -> {
            // 四角火花 + 蓝紫粉渐变
            val spark = Path().apply {
                moveTo(0.5f * u, 0.12f * u)
                quadraticTo(0.56f * u, 0.38f * u, 0.88f * u, 0.5f * u)
                quadraticTo(0.56f * u, 0.62f * u, 0.5f * u, 0.88f * u)
                quadraticTo(0.44f * u, 0.62f * u, 0.12f * u, 0.5f * u)
                quadraticTo(0.44f * u, 0.38f * u, 0.5f * u, 0.12f * u)
                close()
            }
            drawPath(
                spark,
                Brush.linearGradient(
                    listOf(Color(0xFF4285F4), Color(0xFF9B72CB), Color(0xFFD96570)),
                    start = p(0.15f, 0.15f), end = p(0.85f, 0.85f),
                ),
            )
        }
        Brand.OpenAi -> {
            // 结绳：六个旋转的圆角菱形描边交叠
            val c = p(0.5f, 0.5f)
            for (i in 0 until 6) {
                val a = i * 60.0 * PI / 180.0
                val cx = c.x + (cos(a) * 0.16f * u).toFloat()
                val cy = c.y + (sin(a) * 0.16f * u).toFloat()
                drawCircle(Color.White, 0.17f * u, Offset(cx, cy), style = Stroke(0.075f * u))
            }
        }
        Brand.Kimi -> {
            // 白 K + 斜切条纹
            val w = Color.White
            line(p(0.34f, 0.24f), p(0.34f, 0.76f), w, 0.11f)
            line(p(0.68f, 0.24f), p(0.40f, 0.52f), w, 0.11f)
            line(p(0.46f, 0.46f), p(0.70f, 0.76f), w, 0.11f)
            // 右上斜纹（Kimi 标志性的条纹切口）
            line(p(0.62f, 0.18f), p(0.82f, 0.18f), w, 0.055f)
            line(p(0.68f, 0.30f), p(0.84f, 0.30f), w, 0.055f)
        }
        Brand.Qwen -> {
            // 紫色几何 Q：圆环 + 右下三角尾
            val purple = Color.White
            drawCircle(purple, 0.27f * u, p(0.48f, 0.47f), style = Stroke(0.13f * u))
            val tail = Path().apply {
                moveTo(0.58f * u, 0.58f * u); lineTo(0.84f * u, 0.84f * u); lineTo(0.60f * u, 0.84f * u); close()
            }
            drawPath(tail, purple)
        }
        Brand.MiniMax -> {
            // 红色声波竖条
            val heights = listOf(0.30f, 0.52f, 0.72f, 0.52f, 0.30f)
            heights.forEachIndexed { i, h ->
                val x = 0.24f + i * 0.13f
                line(p(x, 0.5f - h / 2), p(x, 0.5f + h / 2), Color.White, 0.075f)
            }
        }
        Brand.Glm -> {
            // 蓝底白 Z 几何字
            val w = Color.White
            line(p(0.28f, 0.28f), p(0.72f, 0.28f), w, 0.12f)
            line(p(0.72f, 0.28f), p(0.28f, 0.72f), w, 0.12f)
            line(p(0.28f, 0.72f), p(0.72f, 0.72f), w, 0.12f)
        }
        Brand.Doubao -> {
            // 豆形：倾斜圆角豆 + 高光点
            val bean = Path().apply {
                moveTo(0.62f * u, 0.16f * u)
                cubicTo(0.84f * u, 0.26f * u, 0.86f * u, 0.58f * u, 0.66f * u, 0.76f * u)
                cubicTo(0.48f * u, 0.92f * u, 0.20f * u, 0.84f * u, 0.16f * u, 0.58f * u)
                cubicTo(0.12f * u, 0.34f * u, 0.40f * u, 0.08f * u, 0.62f * u, 0.16f * u)
                close()
            }
            drawPath(bean, Color.White)
            drawCircle(Color(0xFF1664FF), 0.07f * u, p(0.42f, 0.40f))
        }
        Brand.Step -> {
            // 阶梯块：三级台阶
            val w = Color.White
            drawRoundRect(w, p(0.18f, 0.62f), Size(0.24f * u, 0.20f * u), CornerRadius(0.04f * u))
            drawRoundRect(w, p(0.40f, 0.42f), Size(0.24f * u, 0.20f * u), CornerRadius(0.04f * u))
            drawRoundRect(w, p(0.62f, 0.22f), Size(0.24f * u, 0.20f * u), CornerRadius(0.04f * u))
        }
        Brand.Silicon -> {
            // 流线 S：两段弧
            val w = Color.White
            val s = Path().apply {
                moveTo(0.68f * u, 0.30f * u)
                cubicTo(0.60f * u, 0.16f * u, 0.34f * u, 0.16f * u, 0.32f * u, 0.34f * u)
                cubicTo(0.30f * u, 0.52f * u, 0.70f * u, 0.48f * u, 0.68f * u, 0.66f * u)
                cubicTo(0.66f * u, 0.84f * u, 0.40f * u, 0.84f * u, 0.32f * u, 0.70f * u)
            }
            drawPath(s, w, style = Stroke(0.11f * u, cap = StrokeCap.Round))
        }
        Brand.OpenRouter -> {
            // 路由节点：三点连线
            val w = Color.White
            line(p(0.28f, 0.30f), p(0.50f, 0.52f), w, 0.07f)
            line(p(0.72f, 0.30f), p(0.50f, 0.52f), w, 0.07f)
            line(p(0.50f, 0.52f), p(0.50f, 0.74f), w, 0.07f)
            listOf(p(0.28f, 0.28f), p(0.72f, 0.28f), p(0.50f, 0.76f)).forEach {
                drawCircle(w, 0.09f * u, it)
            }
        }
        Brand.Grok -> {
            // 白 X 斜杠
            val w = Color.White
            line(p(0.28f, 0.24f), p(0.72f, 0.76f), w, 0.13f)
            line(p(0.72f, 0.24f), p(0.44f, 0.56f), w, 0.13f)
        }
        Brand.Ollama -> {
            // 羊驼脸：双耳 + 眼鼻
            val ink = Color(0xFF111111)
            line(p(0.34f, 0.18f), p(0.34f, 0.44f), ink, 0.10f)
            line(p(0.66f, 0.18f), p(0.66f, 0.44f), ink, 0.10f)
            drawCircle(ink, 0.05f * u, p(0.40f, 0.56f))
            drawCircle(ink, 0.05f * u, p(0.60f, 0.56f))
            line(p(0.44f, 0.74f), p(0.56f, 0.74f), ink, 0.07f)
        }
        Brand.Vllm -> {
            val w = Color.White
            line(p(0.26f, 0.26f), p(0.50f, 0.76f), w, 0.13f)
            line(p(0.74f, 0.26f), p(0.50f, 0.76f), w, 0.13f)
        }
        Brand.Generic -> Unit
    }
}

/**
 * 已添加档案的品牌图标：按 baseUrl 反查预设借标志；
 * ChatGPT 订阅档案用 OpenAI 结绳；自定义/未知端点给中性色块 + 名称首字。
 */
@Composable
fun ProfileVendorIcon(name: String, baseUrl: String, isChatGpt: Boolean, size: Dp = 40.dp) {
    val preset = Endpoints.presetForProfile(baseUrl)
    when {
        preset != null -> VendorIcon(preset, size)
        isChatGpt -> VendorMark(Brand.OpenAi, "O", 0xFF0D0D0D, size)
        else -> VendorMark(
            Brand.Generic,
            name.trim().take(1).ifBlank { "?" },
            0xFF8A8F98,
            size,
        )
    }
}

/**
 * 用系统浏览器打开官方链接；无浏览器/被拦截时静默失败，不崩溃、不预加载。
 * 复用 ChangelogDialog.openUrl（带 FLAG_ACTIVITY_NEW_TASK：
 * app.ctx 是 applicationContext，不带 flag startActivity 必抛）。
 */
fun openExternalUrl(ctx: Context, url: String) {
    if (url.isBlank()) return
    openUrl(ctx, url)
}
