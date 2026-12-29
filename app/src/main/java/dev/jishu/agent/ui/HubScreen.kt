package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.jishu.agent.core.NotifyBus
import dev.jishu.agent.core.Schedule
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.Usage
import dev.jishu.agent.core.UsageSnapshot
import dev.jishu.agent.core.formatTokens
import dev.jishu.agent.core.nextTriggerText
import dev.jishu.agent.core.unfinishedTasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一条「会话 + 它的任务」：sid 用数据库主键，点行跳会话不靠标题反查（重名会跳错）。 */
private data class SessionTask(val sid: Long, val sessionTitle: String, val task: TaskItem)

/**
 * 中枢页：机枢的 mission control —— 「需要你 / 运行中 / 最近完成」三段，置顶优先。
 *
 * 替换旧「总览」页：旧页的每日简报 / 用量 / 余额 / 自动化 / 定时任务 / 通知 / 设备 / 垃圾清理
 * 全部保留在底部「状态与自动化」折叠区，默认收起，展开后与旧总览一致，避免功能回退。
 *
 * 数据流：状态驱动 —— 读取 AppState 的 Compose 状态（runningJobs / teamTasks /
 * approvalState / sessionMetas / recentFinishes），经纯函数 RunCenter.build 组装成卡片；
 * 不再做旧的 30 秒全量扫描轮询（旧卡片区展开时才有自己的 30 秒轻量轮询）。
 * 秒级「已用时 / 剩余秒数」由本页一个独立秒针 tick 驱动，只影响中枢页自身重组。
 */
@Composable
fun HubScreen(app: AppState, onBack: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    // 进页刷一次：会话列表（置顶 / 标题）与团队任务（跨会话持久化）
    LaunchedEffect(Unit) {
        app.refreshSessions()
        app.refreshTeamTasks()
    }
    // 独立秒针：驱动「已用时 / 剩余秒数」文案
    var tick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1000)
            tick = System.currentTimeMillis()
        }
    }

    val snap = app.hubSnapshot()
    val notifyOn = Perms.notificationsOn(ctx)
    val listState = rememberLazyListState()

    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        val subtitle = buildString {
            if (snap.needYouCount > 0) append("${snap.needYouCount} 项需要你")
            if (snap.needYouCount > 0 && snap.runningCount > 0) append(" · ")
            if (snap.runningCount > 0) append("${snap.runningCount} 个运行中")
            if (isEmpty()) append("一切安静")
        }
        JHeader(
            title = "任务中枢",
            subtitle = subtitle,
            subtitleColor = when {
                snap.needYouCount > 0 -> Danger
                snap.runningCount > 0 -> AccentDeep
                else -> TextDim
            },
            titleSize = 22.sp,
            titleWeight = FontWeight.Bold,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { if (onBack != null) JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
            barAlpha = dev.jishu.agent.core.headerBarAlpha(app.glassCfg.top, app.glassCfg.alpha),
            fadeBottom = app.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
            actions = {
                Text(
                    "刷新",
                    color = AccentDeep,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            app.refreshSessions()
                            app.refreshTeamTasks()
                            tick = System.currentTimeMillis()
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            },
        )

        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = with(density) { headerPx.toDp() } + 4.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!notifyOn) {
                item { HubNotifyHintCard() }
            }

            val needsYou = snap.needsYou
            val running = snap.running
            val done = snap.done
            val pinnedSessions = app.sessions().filter { it.pinned }

            if (needsYou.isEmpty() && running.isEmpty() && done.isEmpty()) {
                item { HubStartCard(app) }
            }
            if (needsYou.isNotEmpty()) {
                item { HubSectionHeader("需要你", "${needsYou.size} 项", Danger) }
                items(needsYou, key = { it.key }) { card -> HubRunCard(card, app, tick) }
            }
            if (running.isNotEmpty()) {
                item { HubSectionHeader("运行中", "${running.size} 个", AccentDeep) }
                items(running, key = { it.key }) { card -> HubRunCard(card, app, tick) }
            }
            if (pinnedSessions.isNotEmpty()) {
                item { PinnedSessionsRow(app, pinnedSessions) }
            }
            if (done.isNotEmpty()) {
                item { HubSectionHeader("最近完成", "${done.size} 条", TextSub) }
                itemsIndexed(done, key = { i, c -> c.key + "#" + i }) { _, card -> HubRunCard(card, app, tick) }
            }
            item { HubLegacyToggle(app) }
            if (app.shell.hubLegacyOpen) {
                item { HubLegacyArea(app) }
            }
        }
    }
}

/** 通知权限关闭时的顶部提示条：点一下直达系统通知设置页 */
@Composable
private fun HubNotifyHintCard() {
    val ctx = LocalContext.current
    JCard(
        bg = WarnSoft,
        border = Warn,
        onClick = { runCatching { ctx.startActivity(Perms.intentFor(ctx, "notify")) } },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "通知已关闭，后台提醒不可用",
                color = Warn,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text("去开启 ›", color = AccentDeep, fontSize = 12.sp)
        }
    }
}

/** 「状态与自动化」折叠区开关（展开态放 UiShellState，切 tab 回来保持） */
@Composable
private fun HubLegacyToggle(app: AppState) {
    val open = app.shell.hubLegacyOpen
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { app.shell.hubLegacyOpen = !open }.padding(horizontal = 4.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("状态与自动化", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    "每日简报 / 用量余额 / 进行中任务 / 自动化 / 定时任务 / 通知 / 设备 / 垃圾清理",
                    color = TextDim,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Text(if (open) "收起" else "展开", color = AccentDeep, fontSize = 12.sp)
        }
        JDivider(Modifier.padding(horizontal = 4.dp))
    }
}

/**
 * 旧总览全部卡片（折叠区内容）。
 *
 * 只在本区展开且中枢页可见时组合，内部 30 秒轻量轮询随之启停；
 * 卡片本体（BriefingCard / BalancesCard / AutomationCard / DeviceCard / JunkCleanCard）原样复用。
 */
@Composable
private fun HubLegacyArea(app: AppState) {
    var tick by remember { mutableStateOf(0) }
    var snap by remember { mutableStateOf(UsageSnapshot()) }
    var allTasks by remember { mutableStateOf<List<SessionTask>>(emptyList()) }
    var schedules by remember { mutableStateOf<List<Schedule>>(emptyList()) }
    var notices by remember { mutableStateOf<List<NotifyBus.N>>(emptyList()) }

    LaunchedEffect(tick) {
        while (isActive) {
            val sessions = app.sessions().take(30)
            allTasks = withContext(Dispatchers.IO) {
                runCatching {
                    sessions.flatMap { meta ->
                        app.repo.listTasks(meta.id).map { SessionTask(meta.id, meta.title, it) }
                    }
                }.getOrDefault(emptyList())
            }
            snap = Usage.snapshot(app.prefs)
            schedules = app.prefs.schedules
            notices = NotifyBus.recent(5).reversed()
            delay(30_000)
        }
    }

    val busySessions = app.busySessions()
    val active = remember(allTasks) {
        val unfinished = unfinishedTasks(allTasks.map { it.task })
        unfinished.mapNotNull { t -> allTasks.firstOrNull { it.task.id == t.id } }
    }
    val enabledScheds = schedules.count { it.enabled }
    val balance = app.balanceState.balance
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val idle = active.isEmpty() && busySessions.isEmpty()

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        /* ---- 每日简报（自带生成/定时推送/解读入口） ---- */
        BriefingCard(app)

        /* ---- 今日用量与余额 ---- */
        JCard {
            JCardTitle("今日用量") {
                if (balance != null) JChip(balance.display(), AccentDeep, AccentSoft)
                else if (app.balanceState.balanceLoading) JChip("余额查询中", TextSub, CardAlt)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                JStat(formatTokens(snap.todayTokens), "tokens", Modifier.weight(1f))
                JStat(snap.todayRequests.toString(), "请求", Modifier.weight(1f))
                JStat(snap.todayTools.toString(), "工具调用", Modifier.weight(1f))
            }
            JInfoRow(
                "累计 ${formatTokens(snap.totalTokens)} tokens",
                if (snap.todayCacheHitRate < 0) "缓存命中：端点未返回缓存字段"
                else "今日缓存命中 ${snap.todayCacheHitRate}% · 工具失败率 ${snap.failRate}%",
            )
        }

        /* ---- 订阅余额：每家厂商一行 ---- */
        BalancesCard(app)

        /* ---- 进行中任务 ---- */
        JCard {
            JCardTitle("进行中") {
                JChip(
                    if (idle) "空闲" else "${active.size} 个任务",
                    if (idle) TextSub else AccentDeep,
                    if (idle) CardAlt else AccentSoft,
                )
            }
            if (active.isEmpty()) {
                JHint(
                    if (busySessions.isNotEmpty()) "有会话正在工作，但还没建任务清单"
                    else "没有进行中的任务。去对话页给机枢派活",
                )
            } else {
                active.take(5).forEach { st ->
                    JNavRow(
                        title = st.task.title,
                        subtitle = "${st.sessionTitle} · ${st.task.statusText}",
                        trailing = {
                            Text(st.task.progressText, color = AccentDeep, fontSize = 12.sp)
                        },
                        onClick = { app.openSessionFromHub(st.sid) },
                    )
                }
                if (active.size > 5) JHint("另有 ${active.size - 5} 个进行中任务")
            }
        }

        /* ---- 场景自动化 ---- */
        AutomationCard(app)

        /* ---- 定时任务 ---- */
        JCard {
            JCardTitle("定时任务") {
                JChip("$enabledScheds 个启用", TextSub, CardAlt)
            }
            if (schedules.isEmpty()) {
                JHint("还没有定时任务。设置 → 自动化里添加，或直接跟机枢说「每天 8 点…」")
            } else {
                val now = System.currentTimeMillis()
                schedules.sortedByDescending { it.enabled }.take(5).forEach { s ->
                    JInfoRow(s.name, "${s.human()} · 下次：${nextTriggerText(s, now)}")
                }
                if (schedules.size > 5) JHint("另有 ${schedules.size - 5} 个，见设置 → 自动化")
            }
        }

        /* ---- 最近通知 ---- */
        JCard {
            JCardTitle("最近通知") {
                JChip("${NotifyBus.size()} 条缓存", TextSub, CardAlt)
            }
            if (notices.isEmpty()) {
                JHint("暂无通知。开启通知读取权限后，这里显示最近几条")
            } else {
                notices.forEach { n ->
                    JInfoRow("${n.app} · ${fmt.format(Date(n.ts))}", n.title.ifBlank { n.text })
                }
            }
        }

        /* ---- 设备状态 ---- */
        DeviceCard(app)

        /* ---- 垃圾清理 ---- */
        JunkCleanCard(app)
    }
}
