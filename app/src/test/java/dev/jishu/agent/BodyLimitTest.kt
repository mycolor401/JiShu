package dev.jishu.agent

import dev.jishu.agent.core.BodyLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** 响应体硬上限单测：不能让对方决定我们读多少。 */
class BodyLimitTest {

    @Test
    fun readsWholeBodyWhenUnderLimit() {
        val data = "hello world".toByteArray()
        val r = BodyLimit.read(ByteArrayInputStream(data), maxBytes = 1024)
        assertEquals("hello world", r.text)
        assertFalse(r.truncated)
        assertEquals(data.size, r.bytesRead)
    }

    @Test
    fun stopsAtLimitAndFlagsTruncation() {
        val data = ByteArray(5000) { 'a'.code.toByte() }
        val r = BodyLimit.read(ByteArrayInputStream(data), maxBytes = 1000)
        assertTrue(r.truncated)
        assertEquals(1000, r.bytesRead)
        assertEquals(1000, r.text.length)
    }

    @Test
    fun exactlyAtLimitIsNotTruncated() {
        val data = ByteArray(1000) { 'b'.code.toByte() }
        val r = BodyLimit.read(ByteArrayInputStream(data), maxBytes = 1000)
        assertFalse(r.truncated)
        assertEquals(1000, r.bytesRead)
    }

    @Test
    fun emptyBodyIsSafe() {
        val r = BodyLimit.read(ByteArrayInputStream(ByteArray(0)), maxBytes = 100)
        assertEquals("", r.text)
        assertFalse(r.truncated)
        assertEquals(0, r.bytesRead)
    }

    @Test
    fun hugeStreamDoesNotReadPastLimit() {
        // 10MB 的流，限 1MB：必须只读 1MB 就停（不能再往下走）
        val data = ByteArray(10 * 1024 * 1024) { 'x'.code.toByte() }
        val r = BodyLimit.read(ByteArrayInputStream(data), maxBytes = 1024 * 1024)
        assertTrue(r.truncated)
        assertEquals(1024 * 1024, r.bytesRead)
    }
}
