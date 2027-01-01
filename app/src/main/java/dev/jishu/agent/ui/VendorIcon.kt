package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.R
import dev.jishu.agent.core.Endpoints

/**
 * 厂商品牌头像：原版品牌标志（res/drawable/logo_*.xml）。
 *
 * 图标来源：Lobe Icons（@lobehub/icons-static-svg 1.107.0，MIT 许可证，
 * https://github.com/lobehub/lobe-icons），SVG 路径原样转 Android vector
 * drawable，未改绘；各品牌商标归其厂商所有，仅作厂商识别用途。
 * 完整出处与 MIT 文本见 docs/vendor-icons-NOTICE.md。
 * 认不出的厂商回落品牌色块 + 首字。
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

/** 原版标志 drawable；Generic 无标志走色块首字。 */
private fun brandLogoRes(brand: Brand): Int? = when (brand) {
    Brand.DeepSeek -> R.drawable.logo_deepseek
    Brand.Qwen -> R.drawable.logo_qwen
    Brand.Glm -> R.drawable.logo_zhipu
    Brand.Kimi -> R.drawable.logo_kimi
    Brand.MiniMax -> R.drawable.logo_minimax
    Brand.Doubao -> R.drawable.logo_doubao
    Brand.Step -> R.drawable.logo_stepfun
    Brand.Silicon -> R.drawable.logo_siliconcloud
    Brand.Gemini -> R.drawable.logo_gemini
    Brand.OpenRouter -> R.drawable.logo_openrouter
    Brand.Grok -> R.drawable.logo_grok
    Brand.OpenAi -> R.drawable.logo_openai
    Brand.Anthropic -> R.drawable.logo_anthropic
    Brand.Ollama -> R.drawable.logo_ollama
    Brand.Vllm -> R.drawable.logo_vllm
    Brand.Generic -> null
}

/**
 * 头像底色：原版标志多为彩色/黑色标志配白底；
 * OpenRouter 原版是荧光绿标志配黑底，Anthropic 配米白底。
 * 深色模式下白底头像像 App 图标一样成立，不跟随卡面变色。
 */
private fun brandBg(brand: Brand, fallback: Long): Color = when (brand) {
    Brand.OpenRouter -> Color(0xFF0D0D0D)
    Brand.Anthropic -> Color(0xFFF0EEE6)
    Brand.Generic -> Color(fallback)
    else -> Color.White
}

@Composable
private fun VendorMark(brand: Brand, glyph: String, colorArgb: Long, size: Dp) {
    val res = brandLogoRes(brand)
    Box(
        Modifier
            .size(size)
            .clip(scaledShape(10.dp))
            .background(brandBg(brand, colorArgb))
            .border(
                1.dp,
                // 黑底品牌在深色卡面上靠白描边分界，白底靠黑描边
                if (brand == Brand.OpenRouter)
                    Color.White.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.08f),
                scaledShape(10.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (res != null) {
            Image(
                painter = painterResource(res),
                contentDescription = null,
                // 标志四周留白约 18%，与主流厂商列表的 logo 内边距一致，不贴边
                modifier = Modifier.size(size).padding(size * 0.18f),
            )
        } else {
            Text(
                glyph.take(2),
                color = Color.White,
                fontSize = if (glyph.length > 1) 14.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

/**
 * 已添加档案的品牌图标：按 baseUrl 反查预设借标志；
 * ChatGPT 订阅档案用 OpenAI 原版标志；自定义/未知端点给中性色块 + 名称首字。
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
