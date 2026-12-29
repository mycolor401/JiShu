package dev.jishu.agent.core

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 用量快照。
 * 累计值长期保留（看总量），「今日」部分按天自动归零（看当下节奏）。
 */
data class UsageSnapshot(
    val requests: Long = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val toolCalls: Long = 0,
    val toolFails: Long = 0,
    val todayRequests: Long = 0,
    val todayPrompt: Long = 0,
    val todayCompletion: Long = 0,
    val todayTools: Long = 0,
    /** 输入 token 中被前缀缓存命中的部分（省钱的部分） */
    val cachedTokens: Long = 0,
    val todayCached: Long = 0,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
    val todayTokens: Long get() = todayPrompt + todayCompletion
    val failRate: Int get() = if (toolCalls <= 0L) 0 else ((toolFails * 100) / toolCalls).toInt()

    /** 输入缓存命中率（%）；没有任何输入 token 时返回 -1 表示「暂无数据」 */
    val cacheHitRate: Int
        get() = if (promptTokens <= 0L) -1 else ((cachedTokens * 100) / promptTokens).toInt()

    val todayCacheHitRate: Int
        get() = if (todayPrompt <= 0L) -1 else ((todayCached * 100) / todayPrompt).toInt()
    val isEmpty: Boolean get() = requests == 0L && toolCalls == 0L
}

/**
 * 单个模型的用量桶。key = 站点 host + 模型名：同一家厂商的不同模型分开记
 * （积分/按量计费的厂商，用户要的是「每家哪个模型用了多少」，不是全局总数）。
 *
 * 口径说明：这是**本地 token 账本**，不是厂商账单——积分消耗只有厂商自己知道，
 * 没有公开接口能查。token 数是积分消耗的最直接代理量，够回答「哪个模型烧得多」。
 */
data class ModelUsage(
    val host: String,
    val model: String,
    val requests: Long = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val cachedTokens: Long = 0,
    val todayRequests: Long = 0,
    val todayTokens: Long = 0,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
}

/** 从 baseUrl 提取站点 host（纯函数，JVM 可测）。解析不了退回原串，宁可桶名难看也不丢账。 */
fun usageHostOf(baseUrl: String): String = runCatching {
    java.net.URI(baseUrl.trim()).host?.lowercase() ?: baseUrl.trim()
}.getOrDefault(baseUrl.trim())

/**
 * 往模型桶里累加一笔（纯函数）。prev 必须已按天归零过 today 字段
 * （跨天判断在 JSON 层做，这里不碰时间，保证可复现）。
 */
fun accumulateModelUsage(
    prev: ModelUsage?,
    host: String,
    model: String,
    prompt: Int,
    completion: Int,
    cached: Int,
): ModelUsage {
    val p = prompt.coerceAtLeast(0).toLong()
    val c = completion.coerceAtLeast(0).toLong()
    val h = cached.coerceAtLeast(0).toLong().coerceAtMost(p)
    val base = prev ?: ModelUsage(host = host, model = model)
    return base.copy(
        requests = base.requests + 1,
        promptTokens = base.promptTokens + p,
        completionTokens = base.completionTokens + c,
        cachedTokens = base.cachedTokens + h,
        todayRequests = base.todayRequests + 1,
        todayTokens = base.todayTokens + p + c,
    )
}

/**
 * 本地用量统计：模型请求数、token、工具调用次数与失败率。
 *
 * 全部只存在本机 SharedPreferences，不上报任何地方 —— 用户想知道「这工具到底花了多少」
 * 只能靠这种本地账本，且账本本身不该变成隐私风险。
 */
object Usage {
    private const val KEY = "usage_stats"

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    private fun load(prefs: Prefs): JSONObject =
        runCatching { JSONObject(prefs.rawSp.getString(KEY, "") ?: "") }.getOrElse { JSONObject() }

    private fun rollDay(o: JSONObject) {
        val d = today()
        val old = o.optString("day")
        if (old != d) {
            // 跨天：先把旧的一天归档进 history（day → 当日 tokens），最近 14 天滚动保留，
            // 右侧消耗洞察的「近 7 天」柱状图就靠这份历史。
            if (old.isNotBlank()) {
                val tokens = o.optLong("todayPrompt") + o.optLong("todayCompletion")
                val hist = o.optJSONObject("history") ?: JSONObject()
                hist.put(old, tokens)
                val keys = hist.keys().asSequence().filter { hist.optLong(it) >= 0L }.sorted().toList()
                if (keys.size > 14) keys.drop(keys.size - 14).forEach { hist.remove(it) }
                o.put("history", hist)
            }
            o.put("day", d)
            o.put("todayPrompt", 0L)
            o.put("todayCompletion", 0L)
            o.put("todayRequests", 0L)
            o.put("todayTools", 0L)
            o.put("todayCached", 0L)
        }
    }

    private fun save(prefs: Prefs, o: JSONObject) {
        prefs.rawSp.edit().putString(KEY, o.toString()).apply()
    }

    /*
     * 并发安全：下面几个方法都是「读整份 JSON → 改 → 整份写回」，
     * 中间没有原子性。而多 Agent 团队会并行跑多个子引擎
     * （AppState.scheduleTeamTask 里 scope.launch 起的任务各自 new 一个 AgentEngine），
     * 它们同时调 recordModel/recordTool 时，后写的会把先写的整份覆盖掉，计数字段静默丢失。
     *
     * 加 @Synchronized（object 内方法，JVM 层互斥）即可：记录本身是毫秒级的本地操作，
     * 用不着换成 SQLite 或引入锁对象。snapshot/reset 也一起加，否则读到「写了一半」的
     * SharedPreferences 值虽不至于崩，但会让界面上闪一下明显偏小的数字。
     */

    /**
     * 每次模型请求成功收到 usage 时记一笔。
     * baseUrl/model 非空时同时记进按模型分桶（旧调用点不传 = 只记全局，行为不变）。
     */
    @Synchronized
    fun recordModel(
        prefs: Prefs,
        promptTokens: Int,
        completionTokens: Int,
        cachedTokens: Int = 0,
        baseUrl: String = "",
        model: String = "",
    ) {
        val p = promptTokens.coerceAtLeast(0)
        val c = completionTokens.coerceAtLeast(0)
        // 端点没返回缓存字段时就是 0，别让它把命中率算成负数或超过 100%
        val h = cachedTokens.coerceIn(0, p)
        val o = load(prefs)
        rollDay(o)
        o.put("requests", o.optLong("requests") + 1)
        o.put("promptTokens", o.optLong("promptTokens") + p)
        o.put("completionTokens", o.optLong("completionTokens") + c)
        o.put("todayRequests", o.optLong("todayRequests") + 1)
        o.put("todayPrompt", o.optLong("todayPrompt") + p)
        o.put("todayCompletion", o.optLong("todayCompletion") + c)
        o.put("cachedTokens", o.optLong("cachedTokens") + h)
        o.put("todayCached", o.optLong("todayCached") + h)
        if (model.isNotBlank()) {
            val host = usageHostOf(baseUrl)
            val models = o.optJSONObject("models") ?: JSONObject()
            val key = "$host|$model"
            val prev = models.optJSONObject(key)?.let { m ->
                val sameDay = m.optString("day") == today()
                ModelUsage(
                    host = host, model = model,
                    requests = m.optLong("requests"),
                    promptTokens = m.optLong("prompt"),
                    completionTokens = m.optLong("completion"),
                    cachedTokens = m.optLong("cached"),
                    todayRequests = if (sameDay) m.optLong("tReq") else 0,
                    todayTokens = if (sameDay) m.optLong("tTokens") else 0,
                )
            }
            val next = accumulateModelUsage(prev, host, model, p, c, h)
            models.put(key, JSONObject().apply {
                put("host", next.host); put("model", next.model)
                put("requests", next.requests)
                put("prompt", next.promptTokens); put("completion", next.completionTokens)
                put("cached", next.cachedTokens)
                put("day", today())
                put("tReq", next.todayRequests); put("tTokens", next.todayTokens)
            })
            o.put("models", models)
        }
        save(prefs, o)
    }

    /** 按模型分桶的快照，累计用量降序（烧得最多的排最前）。跨天的 today 字段归零。 */
    @Synchronized
    fun modelSnapshot(prefs: Prefs): List<ModelUsage> {
        val models = load(prefs).optJSONObject("models") ?: return emptyList()
        val out = ArrayList<ModelUsage>()
        models.keys().forEach { key ->
            val m = models.optJSONObject(key) ?: return@forEach
            val sameDay = m.optString("day") == today()
            out += ModelUsage(
                host = m.optString("host"),
                model = m.optString("model"),
                requests = m.optLong("requests"),
                promptTokens = m.optLong("prompt"),
                completionTokens = m.optLong("completion"),
                cachedTokens = m.optLong("cached"),
                todayRequests = if (sameDay) m.optLong("tReq") else 0,
                todayTokens = if (sameDay) m.optLong("tTokens") else 0,
            )
        }
        return out.sortedByDescending { it.totalTokens }
    }

    /** 每次工具执行完记一笔（含失败），用来算失败率 */
    @Synchronized
    fun recordTool(prefs: Prefs, ok: Boolean) {
        val o = load(prefs)
        rollDay(o)
        o.put("toolCalls", o.optLong("toolCalls") + 1)
        o.put("todayTools", o.optLong("todayTools") + 1)
        if (!ok) o.put("toolFails", o.optLong("toolFails") + 1)
        save(prefs, o)
    }

    @Synchronized
    fun snapshot(prefs: Prefs): UsageSnapshot {
        val o = load(prefs)
        val sameDay = o.optString("day") == today()
        return UsageSnapshot(
            requests = o.optLong("requests"),
            promptTokens = o.optLong("promptTokens"),
            completionTokens = o.optLong("completionTokens"),
            toolCalls = o.optLong("toolCalls"),
            toolFails = o.optLong("toolFails"),
            todayRequests = if (sameDay) o.optLong("todayRequests") else 0,
            todayPrompt = if (sameDay) o.optLong("todayPrompt") else 0,
            todayCompletion = if (sameDay) o.optLong("todayCompletion") else 0,
            todayTools = if (sameDay) o.optLong("todayTools") else 0,
            cachedTokens = o.optLong("cachedTokens"),
            todayCached = if (sameDay) o.optLong("todayCached") else 0,
        )
    }

    /**
     * 最近 [days] 天的每日 token 总量（日期升序，最后一项是今天）。
     * 历史归档由 [rollDay] 在跨天时写入；还没写入的日期记 0。
     */
    @Synchronized
    fun dailyTotals(prefs: Prefs, days: Int = 7): List<Pair<String, Long>> {
        val d = days.coerceIn(1, 14)
        val o = load(prefs)
        val hist = o.optJSONObject("history") ?: JSONObject()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val todayKey = today()
        val todayTotal = if (o.optString("day") == todayKey) {
            o.optLong("todayPrompt") + o.optLong("todayCompletion")
        } else 0L
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.DAY_OF_YEAR, -(d - 1))
        val out = ArrayList<Pair<String, Long>>(d)
        repeat(d) {
            val k = fmt.format(cal.time)
            out += k to if (k == todayKey) todayTotal else hist.optLong(k)
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }

    @Synchronized
    fun reset(prefs: Prefs) {
        prefs.rawSp.edit().remove(KEY).apply()
    }
}
