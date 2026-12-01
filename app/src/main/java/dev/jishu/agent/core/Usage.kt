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
        if (o.optString("day") != d) {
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

    /** 每次模型请求成功收到 usage 时记一笔 */
    @Synchronized
    fun recordModel(prefs: Prefs, promptTokens: Int, completionTokens: Int, cachedTokens: Int = 0) {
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
        save(prefs, o)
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

    @Synchronized
    fun reset(prefs: Prefs) {
        prefs.rawSp.edit().remove(KEY).apply()
    }
}
