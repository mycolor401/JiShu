package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import io.github.suqi8.coui.kmp.basic.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.FavoriteFeature

/**
 * 管理中心里的「常用功能收藏夹」编辑区。
 *
 * 这里挑中的每一项，会出现在对话页右滑出来的「常用功能」面板里，点一下直接用。
 * 顺序也是这里定的：面板按这个顺序从上到下渲染。
 *
 * 为什么单独抽一个文件：这个区块要带两个弹窗（选功能、改名字），
 * 塞进已经三千多行的 SettingsScreen 里只会更难读。
 */
@Composable
fun FavoriteFeaturesSection(app: AppState) {
    val p = app.prefs
    // Prefs 本身不是 State，改完要手动回读才能触发重组
    var favs by remember { mutableStateOf(p.favoriteFeatures) }
    var pickerOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<FavoriteFeature?>(null) }

    JCard {
        JCardTitle("已收藏的功能（${favs.size}）") {
            JButton("添加", kind = JBtn.Secondary, small = true) { pickerOpen = true }
        }
        if (favs.isEmpty()) {
            JHint("还没有收藏。收藏过的功能会出现在对话页右滑出来的「常用功能」面板里，点一下直接用。")
        } else {
            favs.forEachIndexed { i, f ->
                if (i > 0) JDivider(Modifier.padding(start = 2.dp))
                val entry = FeatureCatalog.byId(f.id)
                // 上下布局：文字整行，排序/移除图标行下方右对齐（防三图标挤窄说明）
                JListRow(
                    title = f.label.ifBlank { entry?.title ?: f.id },
                    subtitle = listOfNotNull(entry?.group, entry?.subtitle).joinToString(" · "),
                    onClick = { renaming = f },
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // JIconButton 没有 enabled 参数：到头了就画灰、点了也不动
                            JIconButton(
                                Icons.Outlined.KeyboardArrowUp, "上移",
                                tint = if (i > 0) TextSub else TextDim,
                            ) {
                                if (i > 0) {
                                    p.moveFavoriteFeature(f.id, -1)
                                    favs = p.favoriteFeatures
                                }
                            }
                            JIconButton(
                                Icons.Outlined.KeyboardArrowDown, "下移",
                                tint = if (i < favs.size - 1) TextSub else TextDim,
                            ) {
                                if (i < favs.size - 1) {
                                    p.moveFavoriteFeature(f.id, 1)
                                    favs = p.favoriteFeatures
                                }
                            }
                            JIconButton(
                                Icons.Outlined.Delete, "移除",
                                tint = Danger, bg = DangerSoft, border = Color.Transparent,
                            ) {
                                p.removeFavoriteFeature(f.id)
                                favs = p.favoriteFeatures
                            }
                        }
                }
            }
        }
        JHint("上下箭头调顺序，点条目改名字。")
    }

    if (pickerOpen) {
        JAlertDialog(
            onDismissRequest = { pickerOpen = false },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text("挑常用功能", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    FeatureCatalog.groups.forEach { g ->
                        JGroupLabel(g)
                        val groupEntries = FeatureCatalog.all.filter { it.group == g }
                        groupEntries.forEachIndexed { i, e ->
                            val on = favs.any { it.id == e.id }
                            if (i > 0) JDivider(Modifier.padding(start = 8.dp, end = 8.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (on) AccentSoft else Color.Transparent,
                                        RoundedCornerShape(12.dp),
                                    )
                                    .padding(horizontal = 8.dp),
                            ) {
                            JListRow(
                                title = e.title,
                                subtitle = e.subtitle,
                                trailing = {
                                    Switch(
                                        checked = on,
                                        onCheckedChange = { checked ->
                                            if (checked) {
                                                p.upsertFavoriteFeature(FavoriteFeature(e.id))
                                            } else {
                                                p.removeFavoriteFeature(e.id)
                                            }
                                            favs = p.favoriteFeatures
                                        },
                                        modifier = Modifier.scale(0.88f),
                                    )
                                },
                            )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = { pickerOpen = false }) {
                    Text("完成", color = AccentDeep, fontSize = 13.sp)
                }
            },
        )
    }

    renaming?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.label) }
        JAlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text("改个名字", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Column {
                    JField(
                        "显示名", text, { text = it },
                        placeholder = FeatureCatalog.byId(target.id)?.title ?: "",
                    )
                    JHint("留空就用默认名字。")
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    p.upsertFavoriteFeature(target.copy(label = text.trim()))
                    favs = p.favoriteFeatures
                    renaming = null
                }) { Text("保存", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = {
                JDialogTextButton(onClick = { renaming = null }) {
                    Text("取消", color = TextSub, fontSize = 13.sp)
                }
            },
        )
    }
}
