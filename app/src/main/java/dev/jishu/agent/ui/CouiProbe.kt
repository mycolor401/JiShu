package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.Surface
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ThemeController

/**
 * COUI 2.3.0 编译验证探针：只验证工具链 / 依赖 / API 能编译通过，暂未接入任何页面。
 */
@Composable
fun CouiProbeScreen() {
    val controller = remember { ThemeController() }
    COUITheme(controller = controller) {
        Surface(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("COUI probe")
                Button(onClick = {}) { Text("OK") }
            }
        }
    }
}
