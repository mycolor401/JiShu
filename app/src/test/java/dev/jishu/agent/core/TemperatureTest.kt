package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 档案温度收敛测试。null = 不发字段吃端点默认，0 是合法值不能被哨兵吃掉，
 * 脏值（NaN/Infinity/超范围）不能让每次请求都 400。
 */
class TemperatureTest {

    @Test
    fun `留空不发`() {
        assertNull(sanitizeTemperature(null))
        assertNull(ModelProfile().temperature)
    }

    @Test
    fun `零是合法温度不被吃掉`() {
        assertEquals(0.0, sanitizeTemperature(0.0)!!, 0.0)
    }

    @Test
    fun `正常值原样保留`() {
        assertEquals(0.3, sanitizeTemperature(0.3)!!, 0.0)
        assertEquals(1.0, sanitizeTemperature(1.0)!!, 0.0)
        assertEquals(2.0, sanitizeTemperature(2.0)!!, 0.0)
    }

    @Test
    fun `超范围夹到 0 到 2`() {
        assertEquals(0.0, sanitizeTemperature(-0.5)!!, 0.0)
        assertEquals(2.0, sanitizeTemperature(3.5)!!, 0.0)
    }

    @Test
    fun `脏值当没填`() {
        assertNull(sanitizeTemperature(Double.NaN))
        assertNull(sanitizeTemperature(Double.POSITIVE_INFINITY))
        assertNull(sanitizeTemperature(Double.NEGATIVE_INFINITY))
    }
}
