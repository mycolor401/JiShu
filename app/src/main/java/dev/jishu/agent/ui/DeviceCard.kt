package dev.jishu.agent.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Debug
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.batteryTempC
import dev.jishu.agent.core.deviceWarnings
import dev.jishu.agent.core.humanSize
import dev.jishu.agent.core.memInfoKb
import dev.jishu.agent.core.memUsedPct
import dev.jishu.agent.core.uptimeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/** 一次采集的设备快照。-1/null = 该项读取失败，界面显示「—」不编数字。 */
private data class DeviceSnapshot(
    val memPct: Int = -1,
    val memAvailKb: Long = -1,
    val memTotalKb: Long = -1,
    val batteryPct: Int = -1,
    val tempC: Float? = null,
    val charging: Boolean = false,
    val storageFreeGb: Long = -1,
    val storageTotalGb: Long = -1,
    val uptimeSec: Long = -1,
    val network: String = "",
    val appMemMb: Long = -1,
)

/**
 * 设备卡（实用版）：不只报数字，报「能不能干活」。
 *
 * 三块内容：
 *  1. 四格硬指标：内存已用% / 电量(含温度) / 存储可用 / 开机时长；
 *  2. 预警行：内存吃紧、电池偏热、低电未充、存储将满——每条都对应一个可做的动作，
 *     健康时整段不渲染（没有预警就是最好的状态，不占地方）；
 *  3. 机枢自身占用：本进程内存 + 私有数据体积——「清理垃圾」卡的入口依据。
 *
 * 采集全部本地只读（/proc/meminfo、BatteryManager、StatFs、ConnectivityManager、
 * Debug.MemoryInfo），15 秒轮询（比总览其它卡快一档：内存/温度是快变量），
 * 组合销毁即停，不后台空转。
 */
@Composable
fun DeviceCard(app: AppState) {
    val ctx = LocalContext.current
    var snap by remember { mutableStateOf(DeviceSnapshot()) }
    // 私有数据体积单独一条慢通道：它要遍历目录树，是秒级操作；
    // 混进快指标采集里会把整张卡拖到几秒后才显示（用户实测反馈）。
    // 快指标（内存/电量/存储/开机/网络/PSS）全是毫秒级读，进页立刻出。
    var dataMb by remember { mutableStateOf(-1L) }

    LaunchedEffect(Unit) {
        while (isActive) {
            snap = withContext(Dispatchers.IO) { collect(ctx) }
            delay(15_000)
        }
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            val mb = withContext(Dispatchers.IO) { privateDataMb(ctx) }
            if (mb >= 0) dataMb = mb
            // 5 分钟一次：体积是慢变量，且遍历本身有 IO 成本，不值得跟 15 秒轮询
            delay(300_000)
        }
    }

    val warnings = deviceWarnings(snap.memPct, snap.tempC, snap.batteryPct, snap.charging, snap.storageFreeGb)

    JFlatSection(title = "设备", trailing = {
        if (snap.network.isNotBlank()) JStatusChip(snap.network)
    }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            JStat(
                if (snap.memPct < 0) "—" else "${snap.memPct}%",
                "内存已用", Modifier.weight(1f),
            )
            JStat(
                buildString {
                    append(if (snap.batteryPct < 0) "—" else "${snap.batteryPct}%")
                    if (snap.tempC != null) append(" · ${snap.tempC}℃")
                },
                if (snap.charging) "电量 · 充电中" else "电量", Modifier.weight(1f),
            )
        }
        // 行距与列距同为 10dp：JFlatSection 内容列 spacedBy(4dp)，
        // 统计格显形后行间 4 / 列间 10 会看得出网格间距不一致。
        // Spacer 两侧各加一次 4dp，故补 2dp 即 4+2+4=10。
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            JStat(
                if (snap.storageFreeGb < 0) "—" else "${snap.storageFreeGb}G",
                "存储可用", Modifier.weight(1f),
            )
            JStat(
                if (snap.uptimeSec < 0) "—" else uptimeText(snap.uptimeSec),
                "开机时长", Modifier.weight(1f),
            )
        }
        if (warnings.isNotEmpty()) {
            warnings.forEach { w -> JMonoHint("⚠ $w", color = Warn) }
        }
        JInfoRow(
            "机枢占用",
            buildString {
                append("本进程内存 ")
                append(if (snap.appMemMb < 0) "—" else "${snap.appMemMb}M")
                append(" · 私有数据 ")
                append(if (dataMb < 0) "统计中…" else "${dataMb}M")
                if (snap.memAvailKb > 0 && snap.memTotalKb > 0) {
                    append(" · 系统可用内存 ${humanSize(snap.memAvailKb * 1024)}")
                }
            },
        )
    }
}

/** 一次采集。每项独立 runCatching：一项失败不拖垮整卡。IO 线程调用。 */
private fun collect(ctx: Context): DeviceSnapshot {
    var s = DeviceSnapshot()
    runCatching {
        val text = File("/proc/meminfo").readText()
        val total = memInfoKb(text, "MemTotal")
        val avail = memInfoKb(text, "MemAvailable")
        s = s.copy(memTotalKb = total, memAvailKb = avail, memPct = memUsedPct(total, avail))
    }
    runCatching {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        s = s.copy(
            batteryPct = level,
            tempC = batteryTempC(i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1000) ?: -1000),
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
        )
    }
    runCatching {
        val st = StatFs(Environment.getDataDirectory().path)
        s = s.copy(
            storageFreeGb = st.availableBytes / (1024L * 1024 * 1024),
            storageTotalGb = st.totalBytes / (1024L * 1024 * 1024),
        )
    }
    runCatching { s = s.copy(uptimeSec = SystemClock.elapsedRealtime() / 1000) }
    runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        s = s.copy(
            network = when {
                caps == null -> "无网络"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动网络"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "有线"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "其它网络"
            },
        )
    }
    runCatching {
        // totalPss 单位 kB；只算本进程（机枢自己），不含 proot 子进程——
        // 子进程内存归构建容器，混进来会让「机枢占用」虚高一倍且口径说不清
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        s = s.copy(appMemMb = mi.totalPss / 1024L)
    }
    return s
}

/**
 * 私有数据体积（慢通道，5 分钟一次）。
 *
 * 排除 rootfs（20G 构建环境）与 repos（项目仓库）：它们是「环境」不是「机枢的
 * 工作数据」，算进来数字巨大且遍历要几十秒——这正是设备卡加载几秒的根因。
 * onEnter 剪枝在 walkTopDown 里做，不进目录就不产生 IO。
 */
private fun privateDataMb(ctx: Context): Long = runCatching {
    val skip = setOf("rootfs", "repos")
    val bytes = listOf(ctx.filesDir, ctx.cacheDir).sumOf { dir ->
        dir.walkTopDown()
            .onEnter { it == dir || it.name !in skip }
            .filter { it.isFile }
            .sumOf { it.length() }
    }
    bytes / (1024L * 1024)
}.getOrDefault(-1L)