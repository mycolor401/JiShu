package dev.jishu.agent.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 余额查询。
 *
 * 只有部分厂商提供公开余额接口，DeepSeek 的形态是：
 *   GET {origin}/user/balance
 *   Authorization: Bearer <apiKey>
 *   → {"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00",
 *      "granted_balance":"10.00","topped_up_balance":"100.00"}]}
 *
 * 注意接口在站点根路径下，不带 /v1，所以这里把 baseUrl 规整成 scheme://authority 再拼。
 * 其它厂商（OpenAI 兼容的大多数）没有统一余额接口，[supports] 返回 false，UI 显示「—」而不是编个数字。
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

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 当前厂商是否支持余额查询（目前只认 DeepSeek） */
    fun supports(baseUrl: String): Boolean = baseUrl.contains("deepseek", ignoreCase = true)

    /** 站点根地址：https://api.deepseek.com/v1 → https://api.deepseek.com */
    private fun originOf(baseUrl: String): String? = runCatching {
        val u = URI(baseUrl.trim())
        val scheme = u.scheme ?: return null
        val authority = u.authority ?: return null
        "$scheme://$authority"
    }.getOrNull()

    suspend fun fetch(baseUrl: String, apiKey: String): Result<Balance> = withContext(Dispatchers.IO) {
        runCatching {
            if (apiKey.isBlank()) error("未填写 API Key")
            val origin = originOf(baseUrl) ?: error("baseUrl 格式不对：$baseUrl")
            val req = Request.Builder()
                .url("$origin/user/balance")
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Accept", "application/json")
                .get()
                .build()

            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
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
