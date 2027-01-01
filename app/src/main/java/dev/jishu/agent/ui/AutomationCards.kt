package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.AutoRule
import dev.jishu.agent.runtime.BriefingRunner
import dev.jishu.agent.runtime.RuleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 管理中心「自动化」分区的两张卡：每日简报 + 场景自动化
 * （原任务中枢「状态与自动化」二级页迁入，与定时任务同页）。
 *
 * 单独成文件：简报卡自带状态，规则编辑走整页（RuleEditorPage，与脚本库同款）。数据口径：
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
            JButton(
                if (busy) "生成中…" else "立即生成",
                kind = JBtn.Secondary,
                small = true,
                enabled = !busy,
            ) {
                if (busy) return@JButton
                busy = true
                scope.launch {
                    text = withContext(Dispatchers.IO) {
                        runCatching { BriefingRunner.generate(app.ctx, notifyUser = false) }
                            .getOrElse { "生成失败：${it.message}" }
                    }
                    busy = false
                    expanded = true
                }
            }
    }) {
        if (text.isBlank()) {
            JHint("还没有简报。点「立即生成」，或开启下面的定时推送")
        } else {
            val shown = if (expanded) text else text.lineSequence().take(6).joinToString("\n")
            Text(
                shown, color = TextSub, fontSize = 12.5.sp, lineHeight = 17.sp,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JButton(if (expanded) "收起" else "展开全文", kind = JBtn.Ghost, small = true) {
                    expanded = !expanded
                }
                JButton("让机枢解读", kind = JBtn.Secondary, small = true) {
                    // 模型解读是显式动作：填进对话输入框并跳对话页，用户按发送才花钱
                    app.composer.draftRequest = "帮我解读这份简报，指出值得注意的事：\n\n$text"
                    app.shell.navIntent = NavIntent(Screen.Home)
                }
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
    var msg by remember { mutableStateOf("") }
    val openEditor = LocalOpenEditor.current

    fun reload() { rules = app.prefs.autoRules }

    JFlatSection(title = "场景自动化", trailing = {
        JButton("+ 新建", kind = JBtn.Secondary, small = true) {
            val fresh = AutoRule()
            app.settingsHost.editRule = fresh
            openEditor("rule", fresh.id)
        }
    }) {
        if (rules.isEmpty()) {
            JHint("规则 = 触发器 → 动作。如「每天 8 点跑打卡脚本」「微信通知含『老板』就跑回复脚本」")
        } else {
            rules.forEachIndexed { i, r ->
                if (i > 0) JDivider(Modifier.padding(start = 2.dp))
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    JButton("编辑", kind = JBtn.Ghost, small = true) {
                        app.settingsHost.editRule = r
                        openEditor("rule", r.id)
                    }
                    JButton("立即运行", kind = JBtn.Secondary, small = true) {
                        scope.launch {
                            msg = withContext(Dispatchers.IO) {
                                runCatching { RuleEngine.fire(app.ctx, r.id) }
                                    .getOrElse { "执行失败：${it.message}" }
                            }
                            reload()
                        }
                    }
                }
            }
        }
        if (msg.isNotBlank()) JMonoHint(msg)
        JHint("通知触发需通知读取权限；脚本动作需无障碍服务。规则默认停用，开关打开才生效")
    }
}

/**
 * 规则编辑整页（原 RuleEditDialog 整页化，与脚本库编辑页同款）：
 * 白卡分组「基本信息 / 触发器 / 动作」，页底固定栏删除/取消/保存，
 * 有改动返回先确认（EditorPageScaffold）。校验与 core 的约束同口径。
 */
@Composable
internal fun RuleEditorPage(
    app: AppState,
    initial: AutoRule,
    isNew: Boolean,
    onSave: (AutoRule) -> Unit,
    onDelete: (() -> Unit)?,
    onBack: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var trigger by remember { mutableStateOf(initial.trigger) }
    var time by remember { mutableStateOf(initial.time) }
    var pkgFilter by remember { mutableStateOf(initial.pkgFilter) }
    var keyword by remember { mutableStateOf(initial.keyword) }
    var action by remember { mutableStateOf(initial.action) }
    var target by remember { mutableStateOf(initial.target) }
    var cooldown by remember { mutableStateOf(initial.cooldownMin.toString()) }
    var confirming by remember { mutableStateOf(false) }

    val timeOk = trigger != "schedule" || Regex("^([01]?\\d|2[0-3]):[0-5]\\d$").matches(time.trim())
    // 通知触发必须至少一个条件（与 ruleMatchesNotification 的空条件不命中同口径）
    val condOk = trigger != "notify" || pkgFilter.isNotBlank() || keyword.isNotBlank()
    val ready = name.isNotBlank() && target.isNotBlank() && timeOk && condOk
    val dirty = name != initial.name || trigger != initial.trigger || time != initial.time ||
        pkgFilter != initial.pkgFilter || keyword != initial.keyword || action != initial.action ||
        target != initial.target || cooldown != initial.cooldownMin.toString()

    EditorPageScaffold(
        app = app,
        title = if (isNew) "新建规则" else "编辑规则",
        subtitle = "场景自动化",
        dirty = dirty,
        onBack = onBack,
        bottomBar = { requestBack ->
            if (onDelete != null) {
                JButton(
                    if (confirming) "确认删除" else "删除",
                    modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true,
                ) { if (confirming) onDelete() else confirming = true }
            }
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            JButton("保存", modifier = Modifier.weight(1f), small = true, enabled = ready) {
                onSave(
                    initial.copy(
                        name = name.trim(), trigger = trigger, time = time.trim(),
                        pkgFilter = pkgFilter.trim(), keyword = keyword.trim(),
                        action = action, target = target.trim(),
                        cooldownMin = cooldown.toIntOrNull()?.coerceIn(0, 1440) ?: 10,
                    )
                )
            }
        },
    ) {
        JCard {
            JCardTitle("基本信息")
            JField("规则名", name, { name = it }, placeholder = "如：老板消息自动回复")
            Spacer(Modifier.height(6.dp))
            JField("冷却分钟（0=不限）", cooldown, { cooldown = it }, number = true)
            JHint("同一规则两次触发至少间隔这么久，通知刷屏不会连跑。")
        }
        JCard {
            JCardTitle("触发器")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                JPill("每天定点", trigger == "schedule", { trigger = "schedule" })
                JPill("通知到达", trigger == "notify", { trigger = "notify" })
            }
            Spacer(Modifier.height(8.dp))
            if (trigger == "schedule") {
                JField("时刻（HH:mm）", time, { time = it }, placeholder = "08:00")
                if (!timeOk) JMonoHint("时刻格式不对，填如 08:00", color = Warn)
            } else {
                JField("来自应用（包名或应用名，可空）", pkgFilter, { pkgFilter = it }, placeholder = "如：微信 或 com.tencent.mm")
                Spacer(Modifier.height(6.dp))
                JField("内容关键词（可空）", keyword, { keyword = it }, placeholder = "标题或正文包含即命中")
                if (!condOk) JMonoHint("至少填一个条件：无条件全量触发容易自激", color = Warn)
            }
        }
        JCard {
            JCardTitle("动作")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                JPill("跑脚本", action == "script", { action = "script" })
                JPill("跑命令", action == "command", { action = "command" })
            }
            Spacer(Modifier.height(6.dp))
            JField(
                if (action == "script") "脚本名（脚本库里的名字）" else "shell 命令",
                target, { target = it },
                placeholder = if (action == "script") "如：钉钉打卡" else "如：sh /sdcard/backup.sh",
                singleLine = action == "script",
                maxLines = if (action == "script") 1 else 4,
            )
            if (confirming) {
                JMonoHint("删掉后规则不再触发。不可撤销，再点一次「确认删除」。", color = Danger, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
