package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 插件套件中心（模块三）：Bundle 列表 + 已装进度 + 一键安装（安装事务） */
@Composable
fun PluginsScreen(app: AppState, onBack: () -> Unit) {
    val installed = app.installedSkillNames()
    Column(Modifier.fillMaxSize().background(Bg)) {
        // 顶栏：返回 + 标题
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("‹ 返回", color = TextMain, fontSize = 14.sp, modifier = Modifier.clickable { onBack() }.padding(6.dp))
            Text("插件套件", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 8.dp))
        }
        if (app.plugin.pluginMsg.isNotBlank()) {
            Text(app.plugin.pluginMsg, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }

        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(PLUGIN_BUNDLES, key = { it.id }) { b ->
                val done = b.skills.count { it.name in installed }
                val busy = app.plugin.pluginBusy == b.id
                JCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(b.icon, fontSize = 26.sp)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(b.name, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            JHint(b.desc)
                            Text(
                                "已装 $done / ${b.skills.size}",
                                color = if (done == b.skills.size) Accent else TextSub,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    // 技能清单
                    b.skills.forEach { sk ->
                        val has = sk.name in installed
                        Text(
                            (if (has) "✓ " else "○ ") + sk.name,
                            color = if (has) TextMain else TextDim,
                            fontSize = 12.sp,
                        )
                    }
                    // 环境真装清单（区别于纯文档技能：这些会真装工具/环境）
                    if (b.envToolIds.isNotEmpty()) {
                        val envNames = b.envToolIds.map { id ->
                            if (id == "build_env") "构建环境 gradle/java/SDK"
                            else ENV_TOOLS.find { it.id == id }?.name ?: id
                        }
                        Text(
                            "⚙ 环境真装：${envNames.joinToString(" / ")}",
                            color = Accent, fontSize = 11.sp,
                        )
                    }
                    JButton(
                        when {
                            busy -> "安装中…"
                            done == b.skills.size -> "重新安装"
                            else -> "一键安装"
                        },
                        small = true,
                        kind = JBtn.Primary,
                        enabled = app.plugin.pluginBusy == null,
                        onClick = { app.installBundle(b) },
                    )
                }
            }
        }
    }
}
