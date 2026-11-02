package dev.jishu.agent.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 定时任务：让机枢在没人看着的时候干活。
 *
 * 两种模式：
 *  - daily   ：每天 HH:mm 跑一次（比如早上备份、晚上清理）
 *  - interval：每 N 分钟跑一次（比如轮询一个接口）
 *
 * 命令用 /system/bin/sh 执行，可选 root；输出写到 files/schedules/<id>.log，
 * 跑完发一条通知，点开能在设置页里看到结果。
 */
data class Schedule(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(8),
    val name: String = "定时任务",
    val mode: String = "daily",
    val time: String = "08:00",
    val everyMin: Int = 60,
    val command: String = "",
    val root: Boolean = false,
    val enabled: Boolean = false,
    val lastRun: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("mode", mode)
        put("time", time)
        put("everyMin", everyMin)
        put("command", command)
        put("root", root)
        put("enabled", enabled)
        put("lastRun", lastRun)
    }

    /** 人话描述："每天 08:00" / "每 30 分钟" */
    fun human(): String = if (mode == "interval") "每 ${everyMin} 分钟" else "每天 $time"

    companion object {
        fun fromJson(o: JSONObject) = Schedule(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            name = o.optString("name", "定时任务"),
            mode = o.optString("mode", "daily"),
            time = o.optString("time", "08:00"),
            everyMin = o.optInt("everyMin", 60),
            command = o.optString("command"),
            root = o.optBoolean("root", false),
            enabled = o.optBoolean("enabled", false),
            lastRun = o.optLong("lastRun", 0L),
        )

        fun listFromJson(raw: String): List<Schedule> = runCatching {
            val arr = JSONArray(raw.ifBlank { "[]" })
            (0 until arr.length()).mapNotNull {
                runCatching { fromJson(arr.getJSONObject(it)) }.getOrNull()
            }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<Schedule>): String {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }
    }
}
