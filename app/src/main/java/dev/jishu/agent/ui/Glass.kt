package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 玻璃高光层：上沿一条 1dp 白色渐隐线，模拟光源打在玻璃上沿。
 *
 * 不用 Modifier.blur / RenderEffect：minSdk 26 无 RenderEffect（需 API 31+）；
 * 消息流流式期间每 40ms 重组，逐帧重采样背景会吃掉滚动帧率。
 * 玻璃的层次来自「边缘反射 + 填充差」，这层高光在深色背景上观感接近 blur，成本为零。
 */
@Composable
fun BoxScope.GlassHighlight(alpha: Float? = null) {
    val a = alpha ?: LocalJiShuColors.current.glassAlpha
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .align(Alignment.TopCenter)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = a), Color.Transparent),
                )
            )
    )
}

/** 玻璃卡：只在暗色下叠高光，浅色主题保持现有观感。 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    tint: Color = Card,
    borderColor: Color = Line,
    highlight: Float? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Surface(
        modifier = modifier,
        shape = shape,
        color = tint,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(Modifier.fillMaxSize().clip(shape)) {
            content()
            if (LocalJiShuColors.current.dark) GlassHighlight(highlight)
        }
    }
}
