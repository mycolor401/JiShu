package dev.jishu.agent.ui

import android.content.res.ColorStateList
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Checkbox
import io.github.suqi8.coui.kmp.basic.CheckboxDefaults
import io.github.suqi8.coui.kmp.basic.HorizontalDivider
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.ProgressIndicatorDefaults
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.Surface
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.SwitchDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.basic.InputField
import io.github.suqi8.coui.kmp.basic.TextFieldDefaults
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.DpSize
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.window.WindowDialog
import io.github.suqi8.coui.kmp.window.WindowListPopup
import io.github.suqi8.coui.kmp.basic.ListPopupColumn
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ThemeController

/**
 * COUI 2.3.0 编译验证探针：只验证工具链 / 依赖 / API 能编译通过，暂未接入任何页面。
 *
 * 迁移批0扩充：把后续批次要用的 API 逐个实例化，签名以官方文档为准，
 * CI 编译即验证。真实签名记录见迁移方案与提交说明。
 */
@Composable
fun CouiProbeScreen() {
    // CI #45 报本文件 ColorStateList 未解析：显式引用验证该类型可解析（探针用途）。
    val probeColorStateList: ColorStateList? = null
    check(probeColorStateList == null)
    val controller = remember { ThemeController() }
    var checked by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var showDialog by remember { mutableStateOf(false) }
    COUITheme(controller = controller) {
        Scaffold(containerColor = Color.White) {
            Surface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("COUI probe")
                    Button(onClick = {}) { Text("OK") }
                    Button(
                        onClick = {},
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("Primary") }
                    Button(
                        onClick = {},
                        colors = ButtonDefaults.buttonColors(
                            color = Color.LightGray,
                            disabledColor = Color.Gray,
                            contentColor = Color.Black,
                            disabledContentColor = Color.DarkGray,
                        ),
                    ) { Text("Custom") }
                    TextButton(text = "Text", onClick = {})
                    TextButton(
                        text = "PrimaryText",
                        onClick = {},
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                    Switch(
                        checked = checked,
                        onCheckedChange = { checked = it },
                        colors = SwitchDefaults.switchColors(
                            checkedTrackColor = Color.Green,
                            checkedThumbColor = Color.White,
                            uncheckedTrackColor = Color.LightGray,
                            uncheckedThumbColor = Color.White,
                        ),
                    )
                    Checkbox(
                        state = ToggleableState(checked),
                        onClick = { checked = !checked },
                        colors = CheckboxDefaults.checkboxColors(
                            checkedBackgroundColor = Color.Green,
                            checkedForegroundColor = Color.White,
                            uncheckedBackgroundColor = Color.Gray,
                        ),
                    )
                    IconButton(
                        onClick = {},
                        backgroundColor = Color.White,
                        cornerRadius = 20.dp,
                        minWidth = 40.dp,
                        minHeight = 40.dp,
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = "probe", tint = Color.Black)
                    }
                    HorizontalDivider(thickness = 1.dp, color = Color.LightGray)
                    LinearProgressIndicator(
                        progress = 0.5f,
                        modifier = Modifier.fillMaxWidth(),
                        height = 4.dp,
                        colors = ProgressIndicatorDefaults.progressIndicatorColors(
                            foregroundColor = Color.Green,
                            backgroundColor = Color.LightGray,
                        ),
                    )
                    TextField(
                        value = text,
                        onValueChange = { text = it },
                        label = "probe",
                        backgroundMode = TextFieldMode.Rectangle,
                        singleLine = true,
                        maxLines = 1,
                        minLines = 1,
                        minHeight = 54.dp,
                        cornerRadius = 16.dp,
                        insideMargin = DpSize(14.dp, 10.dp),
                        colors = TextFieldDefaults.textFieldColors(
                            labelColor = Color.Gray,
                            borderColor = Color.Green,
                            unfocusedBorderColor = Color.LightGray,
                            errorColor = Color.Red,
                        ),
                        showPasswordToggle = true,
                        isError = false,
                        cursorBrush = SolidColor(Color.Green),
                    )
                    InputField(
                        query = text,
                        onQueryChange = { text = it },
                        onSearch = {},
                        expanded = false,
                        onExpandedChange = {},
                        label = "search",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(text = "Dialog", onClick = { showDialog = true })
                    // 批3探针：Window* 变体无需 Scaffold 宿主（根宿主已撤），
                    // 签名以官方文档 WindowDialog/WindowListPopup 页为准。
                    WindowDialog(
                        show = false,
                        title = "probe",
                        summary = "probe",
                        backgroundColor = Color.White,
                        onDismissRequest = {},
                    ) {
                        DialogButtonBar(
                            negative = DialogButtonBarAction(text = "Cancel", onClick = {}),
                            positive = DialogButtonBarAction(
                                text = "OK", recommended = true, onClick = {},
                            ),
                            neutral = DialogButtonBarAction(text = "Delete", onClick = {}),
                        )
                    }
                    WindowListPopup(
                        show = false,
                        backgroundColor = Color.White,
                        onDismissRequest = {},
                    ) {
                        ListPopupColumn { Text("probe") }
                    }
                    // 探针结论（CI #46，coui-ui 2.3.0）：官方文档现行版的
                    // io.github.suqi8.coui.kmp.menu.WindowDropdownMenu 在 2.3.0
                    // 构件中不存在（menu 包未解析），生产菜单走 WindowListPopup，
                    // 故不实例化。DropdownEntry/DropdownItem 在 basic 包存在，
                    // 保留独立构造验证签名。
                    val probeEntry = DropdownEntry(
                        items = listOf(
                            DropdownItem(text = "A", selected = true, onClick = {}),
                            DropdownItem(text = "Delete", alert = true, onClick = {}),
                        ),
                    )
                    check(probeEntry.toString().isNotEmpty())
                    // 批4 Preference 范式探针：验证 coui-preference 2.3.0 签名
                    PreferenceCategory(title = "probe")
                    Card {
                        CardListGroup {
                            item {
                                SwitchPreference(
                                    title = "probe", summary = "probe",
                                    checked = true, onCheckedChange = {},
                                )
                            }
                            item {
                                ArrowPreference(
                                    title = "probe", summary = "probe",
                                    onClick = {},
                                )
                            }
                        }
                    }
                    OverlayDialog(
                        title = "probe",
                        summary = "probe",
                        show = showDialog,
                        onDismissRequest = { showDialog = false },
                    ) {
                        TextButton(
                            text = "Confirm",
                            onClick = { showDialog = false },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
            }
        }
    }
}
