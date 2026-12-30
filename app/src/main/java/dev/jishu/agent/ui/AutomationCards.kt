package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.AutoRule
import dev.jishu.agent.runtime.BriefingRunner
import dev.jishu.agent.runtime.RuleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 总览页的两张新卡：每日简报 + 场景自动化。
 *
 * 单独成文件而不是塞进 OverviewScreen：这两张卡自带弹窗与编辑状态，
 * 混进总览页会让那个「纯展示」文件长出一倍。数据口径：
 *  - 简报文本读 files/briefing/latest.txt（BriefingRunner 落盘），生成是显式按钮或定时闹钟；
 *  - 规则存 prefs.autoRules，任何变更立刻 RuleEngine.apply 重挂闹钟。
 */

/* ---------------- 每日简报 ---------------- */

@Composable
fun BriefingCard(app: AppState) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(app.prefs.briefingEnabled) }
    var time by remember { mutableStateOf(app.prefs.briefingTime) }
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        text = withContext(Dispatchers.IO) { BriefingRunner.readLatest(app.ctx) }
    }

    JFlatSection(title = "每日简报", trailing = {
            TextButton(
                onClick = {
                    if (busy) return@TextButton
                    busy = true
                    scope.launch {
                        text = withContext(Dispatchers.IO) {
                            runCatching { BriefingRunner.generate(app.ctx, notifyUser = false) }
                                .getOrElse { "生成失败：${it.message}" }
                        }
                        busy = false
                        expanded = true
                    }
                },
                enabled = !busy,
            ) { Text(if (busy) "生成中…" else "立即生成", color = AccentDeep, fontSize = 12.sp) }
    }) {
        if (text.isBlank()) {
            JHint("还没有简报。点「立即生成」，或开启下面的定时推送", maxLines = 2)
        } else {
            val shown = if (expanded) text else text.lineSequence().take(6).joinToString("\n")
            Text(
                shown, color = TextSub, fontSize = 12.sp, lineHeight = 17.sp,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起" else "展开全文", color = TextSub, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    // 模型解读是显式动作：填进对话输入框并跳对话页，用户按发送才花钱
                    app.composer.draftRequest = "帮我解读这份简报，指出值得注意的事：\n\n$text"
                    app.shell.navIntent = NavIntent(Screen.Home)
                }) { Text("让机枢解读", color = AccentDeep, fontSize = 12.sp) }
            }
        }
        JSwitchRow(
            title = "每天定时推送",
            subtitle = "到点自动生成并推一条通知（规则拼装，零模型成本）",
            checked = enabled,
            onChange = {
                enabled = it
                app.prefs.briefingEnabled = it
                RuleEngine.applyBriefing(app.ctx, app.prefs)
            },
        )
        if (enabled) {
            JField("推送时刻", time, { v ->
                time = v
                // 合法才落盘重挂：输入中间态（"8"、"8:"）不该把闹钟排到错误时间
                if (Regex("^([01]?\\d|2[0-3]):[0-5]\\d$").matches(v.trim())) {
                    app.prefs.briefingTime = v.trim()
                    RuleEngine.applyBriefing(app.ctx, app.prefs)
                }
            }, placeholder = "08:00")
        }
    }
}

/* ---------------- 场景自动化 ---------------- */

@Composable
fun AutomationCard(app: AppState) {
    val scope = rememberCoroutineScope()
    var rules by remember { mutableStateOf(app.prefs.autoRules) }
    var editing by remember { mutableStateOf<AutoRule?>(null) }
    var msg by remember { mutableStateOf("") }

    fun reload() { rules = app.prefs.autoRules }

    JFlatSection(title = "自动化", trailing = {
        TextButton(onClick = { editing = AutoRule() }) {
            Text("+ 新建", color = AccentDeep, fontSize = 12.sp)
        }
    }) {
        if (rules.isEmpty()) {
            JHint("规则 = 触发器 → 动作。如「每天 8 点跑打卡脚本」「微信通知含『老板』就跑回复脚本」", maxLines = 2)
        } else {
            rules.forEach { r ->
                JSwitchRow(
                    title = r.name,
                    subtitle = r.describe() + if (r.cooldownMin > 0) " · 冷却 ${r.cooldownMin} 分钟" else "",
                    checked = r.enabled,
                    onChange = { on ->
                        val updated = r.copy(enabled = on)
                        app.prefs.upsertRule(updated)
                        RuleEngine.apply(app.ctx, updated)
                        reload()
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { editing = r }) {
                        Text("编辑", color = TextSub, fontSize = 11.5.sp)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            msg = withContext(Dispatchers.IO) {
                                runCatching { RuleEngine.fire(app.ctx, r.id) }
                                    .getOrElse { "执行失败：${it.message}" }
                                    .lineSequence().firstOrNull().orEmpty().take(60)
                            }
                            reload()
                        }
                    }) { Text("立即运行", color = AccentDeep, fontSize = 11.5.sp) }
                }
            }
        }
        if (msg.isNotBlank()) JMonoHint(msg)
        JHint("通知触发需通知读取权限；脚本动作需无障碍服务。规则默认停用，开关打开才生效", maxLines = 2)
    }

    editing?.let { origin ->
        RuleEditDialog(
            rule = origin,
            isNew = app.prefs.autoRules.none { it.id == origin.id },
            onClose = { editing = null },
            onSave = { r ->
                app.prefs.upsertRule(r)
                RuleEngine.apply(app.ctx, r)
                reload()
                editing = null
            },
            onDelete = {
                app.prefs.deleteRule(origin.id)
                RuleEngine.cancel(app.ctx, origin.id)
                reload()
                editing = null
            },
        )
    }
}

/** 规则编辑弹窗：触发器/动作两段选择 + 条件字段。校验与 core 的约束同口径。 */
@Composable
private fun RuleEditDialog(
    rule: AutoRule,
    isNew: Boolean,
    onClose: () -> Unit,
    onSave: (AutoRule) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember { mutableStateOf(rule.name) }
    var trigger by remember { mutableStateOf(rule.trigger) }
    var time by remember { mutableStateOf(rule.time) }
    var pkgFilter by remember { mutableStateOf(rule.pkgFilter) }
    var keyword by remember { mutableStateOf(rule.keyword) }
    var action by remember { mutableStateOf(rule.action) }
    var target by remember { mutableStateOf(rule.target) }
    var cooldown by remember { mutableStateOf(rule.cooldownMin.toString()) }
    var confirming by remember { mutableStateOf(false) }

    val timeOk = trigger != "schedule" || Regex("^([01]?\\d|2[0-3]):[0-5]\\d$").matches(time.trim())
    // 通知触发必须至少一个条件（与 ruleMatchesNotification 的空条件不命中同口径）
    val condOk = trigger != "notify" || pkgFilter.isNotBlank() || keyword.isNotBlank()
    val ready = name.isNotBlank() && target.isNotBlank() && timeOk && condOk

    JAlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(if (isNew) "新建规则" else "编辑规则", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal)
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
            ) {
                JField("规则名", name, { name = it }, placeholder = "如：老板消息自动回复")
                Spacer(Modifier.height(8.dp))
                Text("触发器", color = TextSub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    JChip("每天定点", if (trigger == "schedule") TextMain else TextSub,
                        if (trigger == "schedule") Line else CardAlt, onClick = { trigger = "schedule" })
                    JChip("通知到达", if (trigger == "notify") TextMain else TextSub,
                        if (trigger == "notify") Line else CardAlt, onClick = { trigger = "notify" })
                }
                Spacer(Modifier.height(8.dp))
                if (trigger == "schedule") {
                    JField("时刻（HH:mm）", time, { time = it }, placeholder = "08:00")
                } else {
                    JField("来自应用（包名或应用名，可空）", pkgFilter, { pkgFilter = it }, placeholder = "如：微信 或 com.tencent.mm")
                    Spacer(Modifier.height(6.dp))
                    JField("内容关键词（可空）", keyword, { keyword = it }, placeholder = "标题或正文包含即命中")
                    if (!condOk) JMonoHint("至少填一个条件：无条件全量触发容易自激", color = Warn)
                }
                Spacer(Modifier.height(8.dp))
                Text("动作", color = TextSub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    JChip("跑脚本", if (action == "script") TextMain else TextSub,
                        if (action == "script") Line else CardAlt, onClick = { action = "script" })
                    JChip("跑命令", if (action == "command") TextMain else TextSub,
                        if (action == "command") Line else CardAlt, onClick = { action = "command" })
                }
                Spacer(Modifier.height(6.dp))
                JField(
                    if (action == "script") "脚本名（脚本库里的名字）" else "shell 命令",
                    target, { target = it },
                    placeholder = if (action == "script") "如：钉钉打卡" else "如：sh /sdcard/backup.sh",
                    singleLine = action == "script",
                    maxLines = if (action == "script") 1 else 4,
                )
                Spacer(Modifier.height(6.dp))
                JField("冷却分钟（0=不限）", cooldown, { cooldown = it }, number = true)
                if (confirming) {
                    JMonoHint("删掉后规则不再触发。不可撤销。", color = Danger, modifier = Modifier.padding(top = 6.dp))
                }
            }
        },
        confirmButton = {
            JDialogTextButton(
                onClick = {
                    onSave(
                        rule.copy(
                            name = name.trim(), trigger = trigger, time = time.trim(),
                            pkgFilter = pkgFilter.trim(), keyword = keyword.trim(),
                            action = action, target = target.trim(),
                            cooldownMin = cooldown.toIntOrNull()?.coerceIn(0, 1440) ?: 10,
                        )
                    )
                },
                enabled = ready,
            ) { Text("保存", color = if (ready) TextMain else TextDim, fontSize = 13.sp) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isNew) {
                    JDialogTextButton(onClick = { if (confirming) onDelete() else confirming = true }, modifier = Modifier.weight(1f)) {
                        Text(if (confirming) "确认删除" else "删除", color = Danger, fontSize = 13.sp, maxLines = 1)
                    }
                }
                JDialogTextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("取消", color = TextSub, fontSize = 13.sp, maxLines = 1) }
            }
        },
    )
}