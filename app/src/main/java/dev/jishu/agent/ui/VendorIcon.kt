package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.Endpoints

/**
 * 厂商品牌简标：品牌色圆角方块 + 首字/首字母（自绘）。
 *
 * 不下载、不嵌入各厂商 logo 素材（侵权），不联网加载图标：
 * 纯 Compose 绘制、无位图分配，列表滚动零开销、离线可用。
 * 底色都是饱和/深色，深浅色模式下白字都可读；同色系厂商靠字形区分。
 */
@Composable
fun VendorIcon(preset: Endpoints.VendorPreset, size: Dp = 40.dp) {
    VendorIcon(
        glyph = preset.glyph.ifBlank { preset.label.take(1) },
        colorArgb = preset.brandColor,
        size = size,
    )
}

@Composable
fun VendorIcon(glyph: String, colorArgb: Long, size: Dp = 40.dp) {
    Box(
        Modifier
            .size(size)
            .clip(scaledShape(10.dp))
            .background(Color(colorArgb))
            // 纯黑系色块（Kimi/OpenAI/xAI）在深色模式下靠描边与底色分界
            .border(1.dp, Color.White.copy(alpha = 0.35f), scaledShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph.take(2),
            color = Color.White,
            fontSize = if (glyph.length > 1) 14.sp else 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/**
 * 已添加档案的品牌图标：按 baseUrl 反查预设借色与字形；
 * ChatGPT 订阅档案用 OpenAI 色；自定义/未知端点给中性色块 + 名称首字。
 */
@Composable
fun ProfileVendorIcon(name: String, baseUrl: String, isChatGpt: Boolean, size: Dp = 40.dp) {
    val preset = Endpoints.presetForBaseUrl(baseUrl)
    when {
        preset != null -> VendorIcon(preset, size)
        isChatGpt -> VendorIcon(glyph = "O", colorArgb = 0xFF0D0D0D, size = size)
        else -> VendorIcon(
            glyph = name.trim().take(1).ifBlank { "?" },
            colorArgb = 0xFF8A8F98,
            size = size,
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
