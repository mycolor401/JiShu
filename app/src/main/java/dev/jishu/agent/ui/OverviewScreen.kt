package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * 总览页：一屏看清「手机 + 智能体」的当下状态。
 *
 * 为什么替换终端 tab：底栏 4 个坑位是最贵的界面资源，终端的能力 90% 被对话页覆盖
 * （直接跟机枢说命令就行），低频功能不该占高频位置。终端本体没删，
 * 降级成子页 8（能力页 → 界面操作 → 终端）。
 *
 * 数据全部来自现成积木，本页只做组合与渲染：
 *  - 用量/余额：Usage.snapshot + balanceState（回合结束会自动刷余额）
 *  - 进行中任务：跨会话查 repo.listTasks，纯逻辑筛选在 core.unfinishedTasks
 *  - 定时任务：prefs.schedules + core.nextTriggerText
 *  - 最近通知：NotifyBus（进程内环形缓冲）
 *  - 设备：DeviceCard 自采自轮询（内存/温度/网络/机枢占用），本页不再重复读
 *
 * 刷新策略：进页拉一次 + 可见期间每 30 秒轻量轮询（都是本地读，无网络请求；
 * 余额不主动刷，跟随回合收尾的既有节流，避免总览页变成新的账单来源）。
 */
@Composable
fun OverviewScreen(app: AppState) {
    var tick by remember { mutableStateOf(0) }
    var snap by remember { mutableStateOf(UsageSnapshot()) }
    var allTasks by remember { mutableStateOf<List<SessionTask>>(emptyList()) }
    var schedules by remember { mutableStateOf<List<Schedule>>(emptyList()) }
    var notices by remember { mutableStateOf<List<NotifyBus.N>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }

    // 可见期间轮询：Crossfade 切走时组合销毁，协程随之取消，不会后台空转。
    // tick 变化（点「刷新」）会重启本 effect，立刻重读一遍。
    LaunchedEffect(tick) {
        while (isActive) {
            // 会话列表用界面缓存（refreshSessions 维护），不在这里再查一遍库；
            // 只取最近 30 个会话的任务，老会话的进行中任务几乎不存在，封顶防全库扫描。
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
            // 设备指标（电量/存储/内存/温度）已整体搬进 DeviceCard 自采自轮询，这里不再重复读
            loaded = true
            delay(30_000)
        }
    }

    val busySessions = app.busySessions()
    // 筛选排序走纯逻辑（有单测），再按任务主键映射回会话——id 全局唯一，重名标题不会错位
    val active = remember(allTasks) {
        val unfinished = unfinishedTasks(allTasks.map { it.task })
        unfinished.mapNotNull { t -> allTasks.firstOrNull { it.task.id == t.id } }
    }
    val enabledScheds = schedules.count { it.enabled }
    val balance = app.balanceState.balance
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val idle = active.isEmpty() && busySessions.isEmpty()

    val overviewListState = androidx.compose.foundation.lazy.rememberLazyListState()

    // 伪玻璃叠层：与能力/设置页同款——内容从半透明顶栏下滚过，顶栏浮在上层
    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        JHeader(
            title = "总览",
            barAlpha = dev.jishu.agent.core.headerBarAlpha(app.glassCfg.top, app.glassCfg.alpha),
            fadeBottom = app.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
            subtitle = when {
                !loaded -> "读取中…"
                busySessions.isNotEmpty() -> "${busySessions.size} 个会话正在工作"
                else -> "一切空闲 · 数据只在本机"
            },
            subtitleColor = if (busySessions.isNotEmpty()) AccentDeep else TextDim,
            subtitleTrailing = {
                // 不能用 TextButton：M3 给它强制 48dp 最小触控高度，把 15dp 的副标题行
                // 撑到 48dp——标题被顶高、副标题被压低，两头都和其它页对不齐（用户实测）。
                // 改成纯文字 + clickable：行高由文字决定，点击区靠 padding 补一点。
                Text(
                    "刷新",
                    color = AccentDeep,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { tick++ }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            },
        )

        LazyColumn(
            Modifier.fillMaxSize(),
            state = overviewListState,
            // 顶部留白 = 实测栏高 + 4dp（其它页 10dp）：总览是信息密度页，缝收得更紧
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = with(density) { headerPx.toDp() } + 4.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            /* ---- 每日简报（自带生成/定时推送/解读入口） ---- */
            item { BriefingCard(app) }

            /* ---- 今日用量与余额 ---- */
            item {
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
            }

            /* ---- 订阅余额：每家厂商一行（进页查一次+手动刷新，不跟轮询） ---- */
            item { BalancesCard(app) }

            /* ---- 进行中任务 ---- */
            item {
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
                                onClick = { app.switchSession(st.sid) },
                            )
                        }
                        if (active.size > 5) JHint("另有 ${active.size - 5} 个进行中任务")
                    }
                }
            }

            /* ---- 场景自动化（规则列表/开关/新建/立即运行） ---- */
            item { AutomationCard(app) }

            /* ---- 定时任务 ---- */
            item {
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
            }

            /* ---- 最近通知 ---- */
            item {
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
            }

            /* ---- 设备状态（实用版：内存/温度/网络/开机时长/机枢占用/可行动预警） ---- */
            item { DeviceCard(app) }

            /* ---- 垃圾清理（最底：低频破坏性动作放最后，误触成本最低） ---- */
            item { JunkCleanCard(app) }
        }
    }
}