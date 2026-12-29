package dev.jishu.agent.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/**
 * 液体玻璃探针（临时）：验证这台设备上 Compose 的
 *  ① GraphicsLayer.record 抓背景 → drawLayer 重绘
 *  ② RenderEffect 真模糊（BlurEffect / android RenderEffect Blur）
 *  ③ AGSL RuntimeShader 折射（RenderEffect.createRuntimeShaderEffect 接到 graphicsLayer.renderEffect）
 * 能不能真的出效果。点一下探针卡即隐藏。
 */
private const val AGSL_GLASS = """
uniform shader content;
uniform float2 uSize;
half4 main(float2 p) {
    float2 c = uSize * 0.5;
    float r = min(uSize.x, uSize.y) * 0.5;
    float2 q = p - c;
    float d = length(q);
    float2 dir = q / max(d, 0.001);
    float edge = smoothstep(r - 120.0, r, d);
    float2 uv = p - dir * edge * 26.0;
    half4 col = content.eval(uv);
    half rr = content.eval(uv + dir * edge * 4.0).r;
    half bb = content.eval(uv - dir * edge * 4.0).b;
    return half4(rr, col.g, bb, col.a);
}
"""

@Composable
fun GlassProbeOverlay() {
    var visible by remember { mutableStateOf(true) }
    if (!visible) return
    Box(Modifier.fillMaxSize().zIndex(50f), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.padding(top = 96.dp).clickable { visible = false }) {
            GlassProbeCard()
        }
    }
}

@Composable
private fun GlassProbeCard() {
    val density = LocalDensity.current
    val bgLayer = rememberGraphicsLayer()
    val cardW = 340.dp
    val cardH = 156.dp
    val glassW = 216.dp
    val glassH = 88.dp
    val glassX = 62.dp
    val glassY = 34.dp
    val gxPx = with(density) { glassX.toPx() }
    val gyPx = with(density) { glassY.toPx() }
    val gwPx = with(density) { glassW.toPx() }
    val ghPx = with(density) { glassH.toPx() }
    val glassShape = RoundedCornerShape(glassH / 2)
    val probe = remember(gwPx, ghPx) {
        var st = ""
        var eff: androidx.compose.ui.graphics.RenderEffect? = null
        if (Build.VERSION.SDK_INT < 33) {
            st = "AGSL 需 API33+"
        } else {
            runCatching {
                val shader = RuntimeShader(AGSL_GLASS)
                shader.setFloatUniform("uSize", gwPx, ghPx)
                val agsl = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
                val blur = android.graphics.RenderEffect.createBlurEffect(
                    16f, 16f, android.graphics.Shader.TileMode.CLAMP,
                )
                val chain = android.graphics.RenderEffect.createChainEffect(agsl, blur)
                eff = chain.asComposeRenderEffect()
                st = "AGSL+Blur OK"
            }.onFailure { st = "ERR " + (it.message ?: it.javaClass.simpleName) }
        }
        st to eff
    }
    val status = probe.first
    val effect = probe.second

    Box(
        Modifier
            .size(cardW, cardH)
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0xFF101418)),
    ) {
        // 彩色背景：录制到 bgLayer 并正常显示（玻璃里会按偏移把这份录制层重绘出来）
        Box(
            Modifier
                .matchParentSize()
                .drawWithContent {
                    bgLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(bgLayer)
                },
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.linearGradient(
                            listOf(
                                Color(0xFF00A870),
                                Color(0xFFFF8A3D),
                                Color(0xFF7C4DFF),
                                Color(0xFF00B8D4),
                            )
                        )
                    ),
            )
            Text(
                "LIQUID GLASS 机枢 0123456789",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 12.dp),
            )
            Text(
                "折射边界与真模糊测试 · Blur+AGSL",
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 30.dp),
            )
            // 普通/模糊对照：同一句字，右半带 5px 模糊
            Text(
                "普通字",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 76.dp, top = 14.dp),
            )
            Text(
                "模糊字",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 16.dp, top = 14.dp)
                    .graphicsLayer { renderEffect = BlurEffect(5f, 5f, TileMode.Clamp) },
            )
            Text(
                status,
                color = Color.White,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 10.dp),
            )
        }

        // 玻璃卡片：重绘背景 → RenderEffect 链（先 blur 内层，再 AGSL 折射外层）
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = glassX, top = glassY)
                .size(glassW, glassH)
                .graphicsLayer {
                    shape = glassShape
                    clip = true
                    renderEffect = effect
                }
                .drawBehind {
                    translate(left = -gxPx, top = -gyPx) { drawLayer(bgLayer) }
                    drawRect(Color.White.copy(alpha = 0.16f))
                    drawRect(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.28f),
                                Color.Transparent,
                                Color.White.copy(alpha = 0.04f),
                            )
                        )
                    )
                },
        )
        // 高光边（画在效果层外，保持锐利）
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = glassX, top = glassY)
                .size(glassW, glassH)
                .border(
                    1.5.dp,
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.85f),
                            Color.White.copy(alpha = 0.15f),
                            Color.White.copy(alpha = 0.5f),
                        )
                    ),
                    glassShape,
                ),
        )
    }
}
