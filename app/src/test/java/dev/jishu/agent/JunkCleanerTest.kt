package dev.jishu.agent

import dev.jishu.agent.core.classifyJunk
import dev.jishu.agent.core.humanSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JunkCleanerTest {

    private val day = 86400_000L

    /* ---------------- 命中 ---------------- */

    @Test
    fun `构建日志超一天命中`() {
        assertEquals("构建与运行日志", classifyJunk("tmp", "jishu_build_123.log", false, 2 * day))
        assertNull(classifyJunk("tmp", "jishu_build_123.log", false, day / 2))
    }

    @Test
    fun `代码备份超三天命中_kt与before与bak`() {
        assertEquals("代码备份", classifyJunk("tmp", "AppState.before-ui.kt", false, 4 * day))
        assertEquals("代码备份", classifyJunk("tmp", "ChatScreen.kt", false, 4 * day))
        assertEquals("代码备份", classifyJunk("tmp", "build.gradle.bak1366", false, 4 * day))
        assertNull(classifyJunk("tmp", "AppState.before-ui.kt", false, 2 * day))
    }

    @Test
    fun `工具输出与截图与后台日志`() {
        assertEquals("工具输出缓存", classifyJunk("tool_out", "1796214770023_sh.txt", false, 2 * day))
        assertEquals("历史截图", classifyJunk("shots", "shot_123.png", false, 4 * day))
        assertEquals("后台任务日志", classifyJunk("bg", "bg020033.log", false, 4 * day))
        // bg 的 .sh 是任务定义，不清
        assertNull(classifyJunk("bg", "bg020033.sh", false, 4 * day))
    }

    @Test
    fun `检查点按目录判_超七天`() {
        assertEquals("过期检查点", classifyJunk("checkpoints", "100", true, 8 * day))
        assertNull(classifyJunk("checkpoints", "108", true, 2 * day))
        // 检查点目录下的散文件不单独命中（整目录删）
        assertNull(classifyJunk("checkpoints", "x.kt.bak", false, 8 * day))
    }

    @Test
    fun `根目录一次性脚本与源码副本与调试残留`() {
        assertEquals("一次性脚本", classifyJunk("", "do_ui.py", false, 4 * day))
        assertEquals("一次性脚本", classifyJunk("", "fix_ripple_all.py", false, 4 * day))
        assertEquals("源码中转副本", classifyJunk("", "AgentMetrics.kt", false, 4 * day))
        assertEquals("调试残留", classifyJunk("", "logcat_all.txt", false, 4 * day))
        assertEquals("调试残留", classifyJunk("", "_exectest", false, 4 * day))
    }

    @Test
    fun `脚本截图超一天`() {
        assertEquals("脚本截图", classifyJunk("cache/script-shots", "s1.png", false, 2 * day))
        assertEquals("脚本截图", classifyJunk("cache/rule-shots", "s2.png", false, 2 * day))
    }

    /* ---------------- 保护边界 ---------------- */

    @Test
    fun `关键文件永不命中`() {
        assertNull(classifyJunk("", "memory.json", false, 100 * day))
        assertNull(classifyJunk("", "busybox", false, 100 * day))
        assertNull(classifyJunk("", "build_jishu.sh", false, 100 * day))
        assertNull(classifyJunk("", "run_build.sh", false, 100 * day))
        assertNull(classifyJunk("", "github.token", false, 100 * day))
        assertNull(classifyJunk("", "selftest.sh", false, 100 * day))
        // 未列出的目录一律不碰
        assertNull(classifyJunk("rootfs", "anything", false, 100 * day))
        assertNull(classifyJunk("repos", "JiShu", true, 100 * day))
        assertNull(classifyJunk("credentials", "pockettools.pass", false, 100 * day))
        assertNull(classifyJunk("skills", "wechat-send", true, 100 * day))
        assertNull(classifyJunk("sessions", "x.json", false, 100 * day))
        // 根目录的子目录不命中（只清散文件）
        assertNull(classifyJunk("", "work", true, 100 * day))
        // 普通 py 不带前缀不命中
        assertNull(classifyJunk("", "important.py", false, 100 * day))
    }

    /* ---------------- humanSize ---------------- */

    @Test
    fun `体积人话`() {
        assertEquals("0B", humanSize(-5))
        assertEquals("512B", humanSize(512))
        assertEquals("1.5K", humanSize(1536))
        assertEquals("73.0M", humanSize(73L * 1024 * 1024))
        assertEquals("20.00G", humanSize(20L * 1024 * 1024 * 1024))
    }
}