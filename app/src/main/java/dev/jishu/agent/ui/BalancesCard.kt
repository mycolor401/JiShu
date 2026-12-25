package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.ModelUsage
import dev.jishu.agent.core.Usage
import dev.jishu.agent.core.formatTokens
import dev.jishu.agent.core.usageHostOf
import dev.jishu.agent.llm.BalanceClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** 一家厂商的余额查询结果。同一 baseUrl+key 的多个档案合并成一行（查的是同一个账户）。 */
private data class VendorBalance(
    val label: String,
    val baseUrl: String,
    val apiKey: String,
    val profileNames: List<String>,
    /** 自定义额度接口三要素（套餐/积分站）；齐全时优先于内置厂商识别 */
    val balanceUrl: String = "",
    val balancePath: String = "",
    val balanceUnit: String = "",
    val result: Result<BalanceClient.Balance>? = null,
) {
    val custom: Boolean get() = balanceUrl.isNotBlank() && balancePath.isNotBlank()
}

/**
 * 按「账户」聚合档案：同 baseUrl + 同 key = 同一个钱包，只查一次。
 * 自定义额度接口取组内第一个配齐的档案（同账户的额度接口必然相同）。
 * 展示名取第一个档案名；不支持余额的厂商也列出来（显示「无余额接口」），
 * 用户要的是「每家都看得到」，藏掉反而像漏了。
 */
private fun groupVendors(profiles: List<ModelProfile>): List<VendorBalance> =
    profiles.filter { it.baseUrl.isNotBlank() }
        .groupBy { it.baseUrl.trim().trimEnd('/') + "|" + it.apiKey }
        .map { (_, group) ->
            val customProf = group.firstOrNull { it.balanceUrl.isNotBlank() && it.balancePath.isNotBlank() }
            VendorBalance(
                label = group.first().name.ifBlank { "未命名" },
                baseUrl = group.first().baseUrl,
                apiKey = group.first().apiKey,
                profileNames = group.map { it.name },
                balanceUrl = customProf?.balanceUrl.orEmpty(),
                balancePath = customProf?.balancePath.orEmpty(),
                balanceUnit = customProf?.balanceUnit.orEmpty(),
            )
        }

/**
 * 订阅余额卡：每家厂商一行余额 + 该家各模型的本地用量明细。
 *
 * 为什么要有明细：积分/按量计费的厂商没有公开余额接口，「总数」回答不了
 * 「哪个模型烧得多」。本地按 host+model 分桶的 token 账本是唯一的消耗代理量
 * （积分换算只有厂商自己知道，这里如实标注口径，不冒充账单）。
 *
 * 成本口径：余额是短 GET，进页查一次 + 手动刷新，不跟 30 秒轮询走——
 * 轮询刷余额会把厂商接口打爆，也违背「总览页纯本地读」的承诺。
 * 失败的行保留失败原因（Key 无效/超时），不静默显示成 0。
 */
@Composable
fun BalancesCard(app: AppState) {
    var vendors by remember { mutableStateOf(groupVendors(app.prefs.profiles)) }
    var modelUsage by remember { mutableStateOf<List<ModelUsage>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    // 刷新信号：0=进页首查，按钮每点一次 +1，LaunchedEffect 按它重启。
    // 必须是组合内状态而不是文件级 var：文件级变量不触发重组，且多实例会互相串。
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(refreshTick) {
        if (loading) return@LaunchedEffect
        loading = true
        // 模型用量是本地读，跟余额一起刷（余额查网络时它早就读完了）
        modelUsage = Usage.modelSnapshot(app.prefs)
        val base = groupVendors(app.prefs.profiles)
        // 不支持的厂商不发请求，直接落成失败结果；支持的并发查
        val results = coroutineScope {
            base.map { v ->
                async {
                    when {
                        v.custom -> v.copy(
                            result = BalanceClient.fetchCustom(v.balanceUrl, v.apiKey, v.balancePath, v.balanceUnit)
                        )
                        !BalanceClient.supports(v.baseUrl) ->
                            v.copy(result = Result.failure(IllegalStateException("无余额接口，可在模型档案里配额度接口")))
                        v.apiKey.isBlank() ->
                            v.copy(result = Result.failure(IllegalStateException("未填 Key")))
                        else -> v.copy(result = BalanceClient.fetch(v.baseUrl, v.apiKey))
                    }
                }
            }.awaitAll()
        }
        vendors = results
        loading = false
    }

    JCard {
        JCardTitle("订阅余额") {
            TextButton(onClick = { refreshTick++ }, enabled = !loading) {
                Text(if (loading) "查询中…" else "刷新", color = AccentDeep, fontSize = 12.sp)
            }
        }
        if (vendors.isEmpty()) {
            JHint("还没有配置模型。设置 → 模型里添加后，这里按厂商显示余额")
        } else {
            vendors.forEach { v ->
                val r = v.result
                val valueText = when {
                    r == null -> "…"
                    r.isSuccess -> r.getOrThrow().display()
                    else -> "—"
                }
                val sub = when {
                    r == null -> "待查询"
                    r.isSuccess -> {
                        val b = r.getOrThrow()
                        buildString {
                            if (b.granted.isNotBlank() && b.granted != "0.00" && b.granted != "0") {
                                append("赠送 ").append(b.granted)
                            }
                            if (b.toppedUp.isNotBlank() && b.toppedUp != "0.00" && b.toppedUp != "0") {
                                if (isNotEmpty()) append(" · ")
                                append("充值 ").append(b.toppedUp)
                            }
                            if (!b.available) {
                                if (isNotEmpty()) append(" · ")
                                append("不可用")
                            }
                            if (isEmpty()) append(v.profileNames.joinToString(" / "))
                        }
                    }
                    else -> r.exceptionOrNull()?.message?.take(50) ?: "查询失败"
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(v.label, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        if (sub.isNotBlank()) {
                            Text(sub, color = if (r?.isFailure == true) Warn else TextDim, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                    Text(
                        valueText,
                        color = when {
                            r?.isSuccess == true && r.getOrThrow().available -> AccentDeep
                            r?.isSuccess == true -> Danger
                            else -> TextDim
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                // 该厂商下各模型的本地用量明细：积分计费没有余额接口，
                // token 账本是「哪个模型烧得多」的唯一本地依据。按 host 匹配，
                // 累计降序（modelSnapshot 已排好），最多 4 行防卡片过长。
                val host = usageHostOf(v.baseUrl)
                val rows = modelUsage.filter { it.host == host }
                rows.take(4).forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().padding(start = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            m.model,
                            color = TextSub, fontSize = 11.5.sp, maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            buildString {
                                append(formatTokens(m.totalTokens))
                                if (m.todayTokens > 0) append(" · 今日 ").append(formatTokens(m.todayTokens))
                                append(" · ").append(m.requests).append(" 次")
                            },
                            color = TextDim, fontSize = 11.sp,
                        )
                    }
                }
                if (rows.size > 4) {
                    Text(
                        "另有 ${rows.size - 4} 个模型…",
                        color = TextDim, fontSize = 11.sp,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
            JHint(
                "内置支持 DeepSeek / 硅基流动 / Moonshot；积分/套餐站在模型档案里填「额度接口」即可实时显示。模型用量是本地 token 账本",
                maxLines = 2,
            )
        }
    }
}