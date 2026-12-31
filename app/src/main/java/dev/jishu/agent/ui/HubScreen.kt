package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 中枢页：机枢的 mission control —— 只留「需要你 / 运行中 / 最近完成」三段。
 *
 * 空闲时只报「暂无待处理任务」，忙时才是主场：多会话并行、多审批排队时
 * 全 App 只有这里能跨会话总览处置。开始卡/置顶/刷新等与抽屉重复的
 * 入口已删；每日简报/场景自动化迁管理中心「自动化」，设备/垃圾清理
 * 迁「运行与诊断」，用量与余额在右侧面板。
 *
 * 数据流：状态驱动 —— 读取 AppState 的 Compose 状态（runningJobs / teamTasks /
 * approvalState / sessionMetas / recentFinishes），经纯函数 RunCenter.build 组装成卡片；
 * 秒级「已用时 / 剩余秒数」由本页一个独立秒针 tick 驱动，只影响中枢页自身重组。
 */
@Composable
fun HubScreen(app: AppState, onBack: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    // 进页刷一次：会话列表（标题）与团队任务（跨会话持久化）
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
            // 只剩最近完成时也别报「暂无」：副标题与下方列表对得上
            if (isEmpty()) {
                if (snap.done.isNotEmpty()) append("最近完成 ${snap.done.size} 条")
                else append("暂无待处理任务")
            }
        }
        JHeader(
            title = "任务中枢",
            subtitle = subtitle,
            subtitleColor = when {
                snap.needYouCount > 0 -> Danger
                snap.runningCount > 0 -> AccentDeep
                else -> TextDim
            },
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { if (onBack != null) JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
            barAlpha = dev.jishu.agent.core.headerBarAlpha(app.glassCfg.top, app.glassCfg.alpha),
            fadeBottom = app.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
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

            if (needsYou.isEmpty() && running.isEmpty() && done.isEmpty()) {
                item { JHint("多会话并行或审批排队时，这里会汇总需要你处置、运行中和刚完成的任务。") }
            }
            if (needsYou.isNotEmpty()) {
                item { HubSectionHeader("需要你", "${needsYou.size} 项", Danger) }
                items(needsYou, key = { it.key }) { card -> HubRunCard(card, app, tick) }
            }
            if (running.isNotEmpty()) {
                item { HubSectionHeader("运行中", "${running.size} 个", AccentDeep) }
                items(running, key = { it.key }) { card -> HubRunCard(card, app, tick) }
            }
            if (done.isNotEmpty()) {
                item { HubSectionHeader("最近完成", "${done.size} 条", TextSub) }
                itemsIndexed(done, key = { i, c -> c.key + "#" + i }) { _, card -> HubRunCard(card, app, tick) }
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
            Text("去开启 ›", color = AccentDeep, fontSize = 12.5.sp)
        }
    }
}
