package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/** 插件套件中心（模块三）：Bundle 列表 + 已装进度 + 一键安装（安装事务） */
@Composable
fun PluginsScreen(app: AppState, onBack: () -> Unit) {
    val installed = app.installedSkillNames()
    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        JHeader(
            title = "插件套件",
            subtitle = "把成套的技能和运行环境一次装齐",
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            leading = { JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = with(density) { headerPx.toDp() } + 8.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            if (app.plugin.pluginMsg.isNotBlank()) {
                item(key = "msg") {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = CardAlt,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            app.plugin.pluginMsg,
                            color = TextSub,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        )
                    }
                }
            }
            items(PLUGIN_BUNDLES, key = { it.id }) { b ->
                val done = b.skills.count { it.name in installed }
                val busy = app.plugin.pluginBusy == b.id
                val frac = if (b.skills.isEmpty()) 0f else done.toFloat() / b.skills.size
                val allDone = b.skills.isNotEmpty() && done == b.skills.size
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = AccentSoft,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(b.icon, fontSize = 17.sp)
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 11.dp)) {
                            Text(
                                b.name,
                                color = TextMain,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            ExpandableDesc(
                                b.desc,
                                maxLines = 2,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        JChip(
                            if (allDone) "已装全" else "$done/${b.skills.size}",
                            if (allDone) AccentDeep else TextSub,
                            if (allDone) AccentSoft else CardAlt,
                        )
                    }

                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = Accent,
                        trackColor = Track,
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )

                    // 技能清单：每项一行浅底圆角格，装了打勾
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        b.skills.forEach { sk ->
                            val has = sk.name in installed
                            Surface(
                                shape = RoundedCornerShape(9.dp),
                                color = if (has) AccentSoft.copy(alpha = 0.55f) else CardAlt,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = if (has) Accent else Track,
                                        modifier = Modifier.size(18.dp),
                                    ) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(
                                                if (has) "✓" else "",
                                                color = Color.White,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                    Text(
                                        sk.name,
                                        color = if (has) TextMain else TextSub,
                                        fontSize = 13.sp,
                                        fontWeight = if (has) FontWeight.Medium else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 9.dp).weight(1f),
                                    )
                                    if (has) {
                                        Text("已安装", color = AccentDeep, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }

                    // 环境真装清单（区别于纯文档技能：这些会真装工具/环境）
                    if (b.envToolIds.isNotEmpty()) {
                        val envNames = b.envToolIds.map { id ->
                            if (id == "build_env") "构建环境 gradle/java/SDK"
                            else ENV_TOOLS.find { it.id == id }?.name ?: id
                        }
                        Text(
                            "⚙ 环境真装：" + envNames.joinToString(" / "),
                            color = Accent,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                        )
                    }
                    JButton(
                        when {
                            busy -> "安装中…"
                            allDone -> "重新安装"
                            else -> "一键安装"
                        },
                        modifier = Modifier.fillMaxWidth(),
                        kind = if (allDone) JBtn.Secondary else JBtn.Primary,
                        enabled = app.plugin.pluginBusy == null,
                        onClick = { app.installBundle(b) },
                    )
                    JDivider()
                }
            }
        }
    }
}
