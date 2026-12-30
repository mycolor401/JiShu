package dev.jishu.agent.core

/**
 * 设备状态的纯逻辑（无 Android 依赖，可 JVM 单测）。
 *
 * 旧设备卡只有「电量 + 存储」两个数字，看一眼就没了。实用化改造后采集：
 * 内存水位 / 电池温度 / 开机时长 / 网络类型 / 机枢自身占用，并给出可行动的预警
 * （内存吃紧会杀后台、温度高会降频、存储满会构建失败——这些才值得占一张卡）。
 * 采集在 ui.DeviceCard 的 IO 协程，这里只放解析与判定。
 */

/** 从 /proc/meminfo 文本里取指定项的 kB 值；取不到返回 -1。纯函数。 */
fun memInfoKb(text: String, key: String): Long {
    val line = text.lineSequence().firstOrNull { it.startsWith("$key:") } ?: return -1
    return line.removePrefix("$key:").trim().split(Regex("\\s+")).firstOrNull()
        ?.toLongOrNull() ?: -1
}

/** 电池温度：BatteryManager 给的是十分之一摄氏度（414 → 41.4℃）。非法值返回 null。 */
fun batteryTempC(tenths: Int): Float? =
    if (tenths <= -1000 || tenths >= 1500) null else tenths / 10f

/** 开机时长人话：90061s → "1天1小时"；不足 1 小时给分钟。纯函数。 */
fun uptimeText(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val d = s / 86400
    val h = (s % 86400) / 3600
    val m = (s % 3600) / 60
    return when {
        d > 0 -> "${d}天${h}小时"
        h > 0 -> "${h}小时${m}分"
        else -> "${m}分钟"
    }
}

/** 内存占用百分比（0..100）；总量非法返回 -1。 */
fun memUsedPct(totalKb: Long, availableKb: Long): Int {
    if (totalKb <= 0 || availableKb < 0) return -1
    return (((totalKb - availableKb) * 100) / totalKb).toInt().coerceIn(0, 100)
}

/**
 * 设备预警：每条都是「用户能据此做点什么」的事实，不做泛泛的健康分。
 * 阈值口径：
 *  - 内存可用 < 15%：后台随时被杀，长任务（构建/下载）该等一等；
 *  - 电池 ≥ 42℃：SoC 开始降频，构建会明显变慢；
 *  - 电量 ≤ 15% 且未充电：长任务可能中途断电；
 *  - 存储可用 < 5G：一次完整构建（rootfs + 产物 + 日志）就可能写满。
 */
fun deviceWarnings(
    memPct: Int,
    tempC: Float?,
    batteryPct: Int,
    charging: Boolean,
    storageFreeGb: Long,
): List<String> = buildList {
    if (memPct in 85..100) add("内存吃紧（已用 $memPct%），后台应用随时被杀，长任务建议稍后再跑")
    if (tempC != null && tempC >= 42f) add("电池 ${tempC}℃ 偏热，芯片可能降频，构建会变慢")
    if (batteryPct in 0..15 && !charging) add("电量 $batteryPct% 偏低且未充电，长任务可能中途断电")
    if (storageFreeGb in 0..4) add("存储仅剩 ${storageFreeGb}G，一次完整构建就可能写满，先清垃圾")
}