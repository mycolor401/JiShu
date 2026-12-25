package dev.jishu.agent

import dev.jishu.agent.core.batteryTempC
import dev.jishu.agent.core.deviceWarnings
import dev.jishu.agent.core.memInfoKb
import dev.jishu.agent.core.memUsedPct
import dev.jishu.agent.core.uptimeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceStatsTest {

    private val meminfo = """
        MemTotal:       15495880 kB
        MemFree:         1812060 kB
        MemAvailable:    6058352 kB
        Buffers:            1332 kB
    """.trimIndent()

    @Test
    fun `meminfo解析_命中与缺失`() {
        assertEquals(15495880L, memInfoKb(meminfo, "MemTotal"))
        assertEquals(6058352L, memInfoKb(meminfo, "MemAvailable"))
        assertEquals(-1L, memInfoKb(meminfo, "SwapTotal"))
        assertEquals(-1L, memInfoKb("", "MemTotal"))
    }

    @Test
    fun `温度换算与非法值`() {
        assertEquals(41.4f, batteryTempC(414))
        assertEquals(0f, batteryTempC(0))
        assertNull(batteryTempC(-1000))
        assertNull(batteryTempC(1500))
    }

    @Test
    fun `开机时长人话`() {
        assertEquals("1天1小时", uptimeText(90061))
        assertEquals("2小时3分", uptimeText(7380))
        assertEquals("45分钟", uptimeText(2700))
        assertEquals("0分钟", uptimeText(-5))
    }

    @Test
    fun `内存百分比与非法输入`() {
        assertEquals(60, memUsedPct(15495880, 6058352))
        assertEquals(0, memUsedPct(100, 100))
        assertEquals(100, memUsedPct(100, 0))
        assertEquals(-1, memUsedPct(0, 50))
        assertEquals(-1, memUsedPct(100, -1))
    }

    @Test
    fun `预警_四条阈值各自触发`() {
        assertTrue(deviceWarnings(90, null, 50, true, 100).any { it.contains("内存吃紧") })
        assertTrue(deviceWarnings(50, 43.5f, 50, true, 100).any { it.contains("偏热") })
        assertTrue(deviceWarnings(50, null, 10, false, 100).any { it.contains("偏低") })
        assertTrue(deviceWarnings(50, null, 50, true, 3).any { it.contains("写满") })
    }

    @Test
    fun `预警_健康状态零条_充电时低电不报`() {
        assertTrue(deviceWarnings(50, 35f, 80, false, 100).isEmpty())
        assertTrue(deviceWarnings(50, null, 10, true, 100).isEmpty())
        // 读取失败(-1)不触发误报
        assertTrue(deviceWarnings(-1, null, -1, false, -1).isEmpty())
    }
}