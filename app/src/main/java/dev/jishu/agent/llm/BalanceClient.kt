package dev.jishu.agent.llm

import dev.jishu.agent.core.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 余额查询（多厂商）。
 *
 * 各家接口形态不同，统一收敛成 [Balance]：
 *  - DeepSeek：GET {origin}/user/balance
 *    → {"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00",...}]}
 *  - 硅基流动：GET {origin}/v1/user/info
 *    → {"code":20000,"data":{"balance":"0.88","chargeBalance":"88.00","totalBalance":"88.88","status":"normal"}}
 *  - Moonshot/Kimi：GET {origin}/v1/users/me/balance
 *    → {"code":0,"data":{"available_balance":49.58,"voucher_balance":46.58,"cash_balance":3.0}}
 *
 * DeepSeek 的接口在站点根路径下（不带 /v1），另两家带 /v1——所以按厂商拼 URL，
 * 不能一套路径打天下。其它厂商没有公开余额接口，[supports] 返回 false，
 * UI 显示「无余额接口」而不是编个数字。
 */
object BalanceClient {

    data class Balance(
        val currency: String,
        val total: String,
        val granted: String = "",
        val toppedUp: String = "",
        val available: Boolean = true,
    ) {
        /** ¥110.00 / $5.00 */
        fun display(): String {
            val symbol = when (currency.uppercase()) {
                "CNY", "RMB" -> "¥"
                "USD" -> "$"
                else -> ""
            }
            return "$symbol$total${if (symbol.isEmpty()) " $currency" else ""}"
        }
    }

    /** 共享连接池；余额是短查询，快点失败比一直转圈有用。 */
    private val http = Http.shortCall

    /** 认得哪家厂商；null = 不支持余额查询。纯函数，单测钉住。 */
    fun vendorOf(baseUrl: String): String? = when {
        baseUrl.contains("deepseek", ignoreCase = true) -> "deepseek"
        baseUrl.contains("siliconflow", ignoreCase = true) -> "siliconflow"
        // moonshot.cn / moonshot.ai / kimi 域名都归 Moonshot 一家
        baseUrl.contains("moonshot", ignoreCase = true) || baseUrl.contains("kimi", ignoreCase = true) -> "moonshot"
        else -> null
    }

    /** 当前厂商是否支持余额查询 */
    fun supports(baseUrl: String): Boolean = vendorOf(baseUrl) != null

    /** 站点根地址：https://api.deepseek.com/v1 → https://api.deepseek.com */
    private fun originOf(baseUrl: String): String? = runCatching {
        val u = URI(baseUrl.trim())
        val scheme = u.scheme ?: return null
        val authority = u.authority ?: return null
        "$scheme://$authority"
    }.getOrNull()

    /** 按厂商拼余额接口 URL；不支持的厂商返回 null。纯函数，单测钉住。 */
    fun balanceUrl(baseUrl: String): String? {
        val origin = originOf(baseUrl) ?: return null
        return when (vendorOf(baseUrl)) {
            "deepseek" -> "$origin/user/balance"
            "siliconflow" -> "$origin/v1/user/info"
            "moonshot" -> "$origin/v1/users/me/balance"
            else -> null
        }
    }

    /**
     * 金额规整成两位小数（Moonshot 返回 49.58894 这种长尾数）。
     * 解析不了就原样返回——宁可显示原始串，也不吞成一个假数字。纯函数。
     */
    fun formatAmount(raw: String): String {
        val v = raw.trim().toDoubleOrNull() ?: return raw
        return String.format(java.util.Locale.US, "%.2f", v)
    }

    /**
     * 自定义额度接口（套餐/积分站）：GET url，Bearer 沿用档案 key，
     * 按点路径取标量当余额。三要素齐全才走这里，否则回落内置厂商识别。
     * 返回的 Balance.currency 放单位（积分/元/次），display() 对未知币种
     * 会输出「数字 单位」，正好是积分站要的形态。
     */
    suspend fun fetchCustom(url: String, apiKey: String, path: String, unit: String): Result<Balance> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (url.isBlank() || path.isBlank()) error("自定义额度接口未配全（URL 与取值路径必填）")
                val req = Request.Builder()
                    .url(url.trim())
                    .apply { if (apiKey.isNotBlank()) addHeader("Authorization", "Bearer $apiKey") }
                    .addHeader("Accept", "application/json")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    // 有上限地读（见 BodyLimit）
                    val body = dev.jishu.agent.core.BodyLimit.readResponse(resp).text
                    if (!resp.isSuccessful) {
                        val hint = when (resp.code) {
                            401, 403 -> "Key 无效或无权限"
                            404 -> "接口地址不存在"
                            else -> "HTTP ${resp.code}"
                        }
                        error("$hint${if (body.isNotBlank()) "：${body.take(120)}" else ""}")
                    }
                    val v = dev.jishu.agent.core.jsonPathValue(body, path)
                        ?: error("路径「$path」取不到值（检查字段名/数组下标）")
                    Balance(
                        currency = unit.trim(),
                        total = formatAmount(v),
                        available = (v.toDoubleOrNull() ?: 1.0) > 0,
                    )
                }
            }
        }

    suspend fun fetch(baseUrl: String, apiKey: String): Result<Balance> = withContext(Dispatchers.IO) {
        runCatching {
            if (apiKey.isBlank()) error("未填写 API Key")
            val vendor = vendorOf(baseUrl) ?: error("该服务没有余额接口")
            val url = balanceUrl(baseUrl) ?: error("baseUrl 格式不对：$baseUrl")
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Accept", "application/json")
                .get()
                .build()

            http.newCall(req).execute().use { resp ->
                // 有上限地读（见 BodyLimit）
                val body = dev.jishu.agent.core.BodyLimit.readResponse(resp).text
                if (!resp.isSuccessful) {
                    // 401 说明 key 不对，404 说明该厂商没这个接口
                    val hint = when (resp.code) {
                        401, 403 -> "Key 无效或无权限"
                        404 -> "该服务没有余额接口"
                        else -> "HTTP ${resp.code}"
                    }
                    error("$hint${if (body.isNotBlank()) "：${body.take(120)}" else ""}")
                }
                val o = JSONObject(body)
                when (vendor) {
                    "siliconflow" -> {
                        val d = o.optJSONObject("data") ?: error("返回里没有 data")
                        Balance(
                            currency = "CNY",
                            total = formatAmount(d.optString("totalBalance", "0")),
                            granted = formatAmount(d.optString("balance", "")),
                            toppedUp = formatAmount(d.optString("chargeBalance", "")),
                            available = d.optString("status") == "normal",
                        )
                    }
                    "moonshot" -> {
                        val d = o.optJSONObject("data") ?: error("返回里没有 data")
                        Balance(
                            currency = "CNY",
                            total = formatAmount(d.optDouble("available_balance", 0.0).toString()),
                            granted = formatAmount(d.optDouble("voucher_balance", 0.0).toString()),
                            toppedUp = formatAmount(d.optDouble("cash_balance", 0.0).toString()),
                            available = d.optDouble("available_balance", 0.0) > 0,
                        )
                    }
                    else -> {
                        val arr = o.optJSONArray("balance_infos")
                            ?: error("返回里没有 balance_infos")
                        if (arr.length() == 0) error("余额列表为空")
                        // 有多个币种时优先人民币，其次第一个
                        var picked = arr.getJSONObject(0)
                        for (i in 1 until arr.length()) {
                            if (arr.getJSONObject(i).optString("currency").equals("CNY", true)) {
                                picked = arr.getJSONObject(i)
                                break
                            }
                        }
                        Balance(
                            currency = picked.optString("currency", "CNY"),
                            total = picked.optString("total_balance", "0"),
                            granted = picked.optString("granted_balance", ""),
                            toppedUp = picked.optString("topped_up_balance", ""),
                            available = o.optBoolean("is_available", true),
                        )
                    }
                }
            }
        }
    }
}
