package dev.jishu.agent

import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 审批策略单测。
 *
 * 这段逻辑决定「危险操作会不会静默执行」，是整个应用里最不能出错的一环，
 * 所以优先级、白名单、风险隔离三件事都单独钉住。
 */
class ApprovalPolicyTest {

    private val noAllow = emptySet<String>()
    private val noSession = emptyMap<String, Boolean>()

    @Test
    fun lowRisk_neverNeedsApproval() {
        assertFalse(
            ApprovalPolicy.needApproval("shell", Risk.LOW, 0, noAllow, noSession)
        )
    }

    @Test
    fun highRisk_needsApprovalByDefault() {
        assertTrue(
            ApprovalPolicy.needApproval("shell", Risk.HIGH, 0, noAllow, noSession)
        )
    }

    /** 档位 1 = 「中风险放行」：只放过 MEDIUM，HIGH 依旧要问 */
    @Test
    fun level1_passesMediumButNotHigh() {
        assertFalse(ApprovalPolicy.needApproval("ui_click", Risk.MEDIUM, 1, noAllow, noSession))
        assertTrue(ApprovalPolicy.needApproval("shell", Risk.HIGH, 1, noAllow, noSession))
    }

    /** 档位 2 = 「只拦高风险」：MEDIUM/HIGH 都放行 */
    @Test
    fun level2_passesMediumButNotHigh() {
        assertFalse(ApprovalPolicy.needApproval("ui_click", Risk.MEDIUM, 2, noAllow, noSession))
        // 档位拉满也不放行 HIGH：这是有意收紧的安全边界（旧实现会静默放行 root 命令），
        // 旧断言 level2_passesEverything 对应的正是那个已修复的漏洞，故随之更正。
        assertTrue(ApprovalPolicy.needApproval("shell", Risk.HIGH, 2, noAllow, noSession))
    }

    @Test
    fun alwaysAllow_passesOnlyExactToolAndRisk() {
        val key = ApprovalPolicy.key("shell", Risk.HIGH)
        val allowed = setOf(key)
        assertFalse(ApprovalPolicy.needApproval("shell", Risk.HIGH, 0, allowed, noSession))
        // 同名工具换个风险等级不能跟着放行
        assertTrue(ApprovalPolicy.needApproval("shell", Risk.MEDIUM, 0, allowed, noSession))
        // 别的工具也不行
        assertTrue(ApprovalPolicy.needApproval("ui_click", Risk.HIGH, 0, allowed, noSession))
    }

    @Test
    fun sessionAllow_scopedToSameToolAndRisk() {
        // 用非命令类工具验「会话级放行」这条路径：bg 自 1435 起属于 COMMAND_TOOLS，
        // 它的 HIGH 用法不再接受工具级授权（见 allowToolLevelGrant 的注释）。
        val key = ApprovalPolicy.key("build_apk", Risk.HIGH)
        val session = mapOf(key to true)
        assertFalse(ApprovalPolicy.needApproval("build_apk", Risk.HIGH, 0, noAllow, session))
        assertTrue(ApprovalPolicy.needApproval("build_apk", Risk.MEDIUM, 0, noAllow, session))
    }

    /** 会话里「拒绝」不能变成永久放行 */
    @Test
    fun sessionDeny_isNotAllow() {
        val key = ApprovalPolicy.key("build_apk", Risk.HIGH)
        val session = mapOf(key to false)
        assertTrue(ApprovalPolicy.needApproval("build_apk", Risk.HIGH, 0, noAllow, session))
    }

    @Test
    fun keyFormat_isStable() {
        assertEquals("shell#HIGH", ApprovalPolicy.key("shell", Risk.HIGH))
    }

    // ---- 命令前缀授权（1429）：放行一条命令不该等于放开整个 sh ----

    @Test
    fun prefix_takesFirstTwoWords() {
        assertEquals("npm install", ApprovalPolicy.commandPrefix("sh", "npm install -g foo"))
        assertEquals("pm list", ApprovalPolicy.commandPrefix("sh", "pm list packages"))
        assertEquals("ls -l", ApprovalPolicy.commandPrefix("sh", "  ls  -l  "))
        assertEquals("ls", ApprovalPolicy.commandPrefix("sh", "ls"))
        // 多行命令：换行是元字符，判为复合命令 → null
        assertEquals(null, ApprovalPolicy.commandPrefix("sh", "ls\nrm -rf /"))
    }

    @Test
    fun prefix_nullForCompoundOrDangerous() {
        // 含元字符 = 复合命令，前缀没有代表性
        assertNull(ApprovalPolicy.commandPrefix("sh", "npm install && rm -rf ~"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "cat a | sh"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "echo x > /data/x"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "cmd1; cmd2"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "`rm -rf /`"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "\$(whoami)"))
        // 第一个词本身危险：不给前缀授权，退回整工具级确认
        assertNull(ApprovalPolicy.commandPrefix("sh", "rm -rf /data/x"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "pm uninstall com.x"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "su -c id"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "dd if=/dev/zero of=/data/x"))
        // 非 sh 工具、空命令
        assertNull(ApprovalPolicy.commandPrefix("write", "npm install"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "   "))
    }

    @Test
    fun prefix_whitelistAllowsOnlyThatPrefix() {
        val pk = ApprovalPolicy.prefixKey("sh", Risk.MEDIUM, "npm install")
        val allowed = setOf(pk)
        // 同一条前缀放行
        assertFalse(
            ApprovalPolicy.needApproval("sh", Risk.MEDIUM, 0, allowed, noSession, "npm install")
        )
        // 换一条命令还是要确认 —— 这正是前缀粒度存在的意义
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.MEDIUM, 0, allowed, noSession, "npm publish")
        )
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.MEDIUM, 0, allowed, noSession, "rm -rf /data")
        )
        // 没有前缀（复合命令 / 非 sh）不能用前缀白名单兜底
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.MEDIUM, 0, allowed, noSession, null)
        )
    }

    @Test
    fun prefix_isScopedToSameToolAndRisk() {
        val pk = ApprovalPolicy.prefixKey("sh", Risk.MEDIUM, "npm install")
        val allowed = setOf(pk)
        // 同前缀但风险等级不同（HIGH）不能跟着放行
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, allowed, noSession, "npm install")
        )
        // 别的工具拿同前缀也不能放行
        assertTrue(
            ApprovalPolicy.needApproval("bg", Risk.MEDIUM, 0, allowed, noSession, "npm install")
        )
    }

    @Test
    fun prefix_sessionAllow_isScopedToo() {
        val pk = ApprovalPolicy.prefixKey("sh", Risk.HIGH, "npm install")
        val session = mapOf(pk to true)
        assertFalse(
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, noAllow, session, "npm install")
        )
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, noAllow, session, "npm view")
        )
        // 会话里拒绝过同一前缀，不能当允许
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, noAllow, mapOf(pk to false), "npm install")
        )
    }

    @Test
    fun prefixFormat_isStable() {
        assertEquals(
            "sh#HIGH#cmd:npm install",
            ApprovalPolicy.prefixKey("sh", Risk.HIGH, "npm install"),
        )
    }

    // ---- 工具级放行的边界（F-04）：高危 shell 的裸 key 不算数 ----

    @Test
    fun highRiskSh_neverGetsToolLevelGrant() {
        // 高危 shell 一旦拿到 sh#HIGH 裸 key，之后所有 root 命令都静默执行
        assertFalse(ApprovalPolicy.allowToolLevelGrant("sh", Risk.HIGH))
        // 其它工具照旧（它们没有「用参数传命令」这个逃逸面）
        assertTrue(ApprovalPolicy.allowToolLevelGrant("build_apk", Risk.HIGH))
        assertTrue(ApprovalPolicy.allowToolLevelGrant("ui_action", Risk.HIGH))
        // sh 的非高危用法也不受影响
        assertTrue(ApprovalPolicy.allowToolLevelGrant("sh", Risk.MEDIUM))
        assertTrue(ApprovalPolicy.allowToolLevelGrant("sh", Risk.LOW))
    }

    @Test
    fun legacyShHighWhitelist_isIgnored() {
        /*
         * 历史包袱：旧版本点「总是允许」会写进 `sh#HIGH` 这条裸白名单，
         * 而它会让整个 root shell 免审批。收紧之后这条旧条目必须失效 ——
         * 否则升级上来的设备等于把这个漏洞留在原地。
         */
        val legacy = setOf(ApprovalPolicy.key("sh", Risk.HIGH))
        assertTrue(
            "历史遗留的 sh#HIGH 白名单必须不再放行高危 shell",
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, legacy, noSession)
        )
        // 别的工具的旧白名单条目不受影响
        val other = setOf(ApprovalPolicy.key("build_apk", Risk.HIGH))
        assertFalse(ApprovalPolicy.needApproval("build_apk", Risk.HIGH, 0, other, noSession))
    }

    @Test
    fun legacyShHighSessionAllow_isIgnoredToo() {
        val session = mapOf(ApprovalPolicy.key("sh", Risk.HIGH) to true)
        assertTrue(ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, noAllow, session))
    }

    @Test
    fun highRiskSh_withPrefix_stillGrantable() {
        // 有命令前缀时走 prefixKey（只放开那一条命令），不受工具级限制
        val pk = ApprovalPolicy.prefixKey("sh", Risk.HIGH, "npm install")
        assertFalse(
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, setOf(pk), noSession, "npm install")
        )
        // 换条命令还是要问
        assertTrue(
            ApprovalPolicy.needApproval("sh", Risk.HIGH, 0, setOf(pk), noSession, "rm -rf /data")
        )
    }

    @Test
    fun highRiskSh_withoutPrefix_needsApprovalEvenIfWhitelisted() {
        // 无前缀（复合命令 / 危险命令）→ 既不能工具级放行，也没有前缀 key 可用
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, setOf(ApprovalPolicy.key("sh", Risk.HIGH)), noSession, null
            )
        )
    }

    // ---- 整条命令授权（1433）：复合命令的授权粒度，逐字相同才命中 ----

    @Test
    fun fullCommandGrant_allowsExactOnly() {
        val cmd = "cd /data/user/0/dev.jishu.agent/files && python3 -c \"import json\""
        val fk = ApprovalPolicy.fullKey("sh", Risk.HIGH, cmd)
        val allowed = setOf(fk)
        // 逐字相同的这条命令 → 不再弹窗（这才是修用户「点几十次」的地方）
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, allowed, noSession,
                commandPrefix = null, fullCommand = cmd,
            )
        )
        // 改一个字符就要重新问（粒度就是这么窄）
        val modified = cmd.replace("python3", "python3 ")
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, allowed, noSession,
                commandPrefix = null, fullCommand = modified,
            )
        )
        // 换一条完全不同的命令也要问
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, allowed, noSession,
                commandPrefix = null, fullCommand = "rm -rf /data/system",
            )
        )
    }

    @Test
    fun fullCommandGrant_doesNotLeakToOtherRiskOrTool() {
        val cmd = "cd /tmp && ls -la"
        val fk = ApprovalPolicy.fullKey("sh", Risk.MEDIUM, cmd)
        val allowed = setOf(fk)
        // 同命令但风险等级不同（HIGH）不能跟着放行
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, allowed, noSession,
                commandPrefix = null, fullCommand = cmd,
            )
        )
        // 别的工具拿同一串文本也不能放行
        assertTrue(
            ApprovalPolicy.needApproval(
                "bg", Risk.MEDIUM, 0, allowed, noSession,
                commandPrefix = null, fullCommand = cmd,
            )
        )
    }

    @Test
    fun fullCommandGrant_sessionScoped() {
        val cmd = "cmd1 && cmd2"
        val fk = ApprovalPolicy.fullKey("sh", Risk.HIGH, cmd)
        val session = mapOf(fk to true)
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, noAllow, session,
                commandPrefix = null, fullCommand = cmd,
            )
        )
        // 会话里拒绝过同一条，不能当允许
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, noAllow, mapOf(fk to false),
                commandPrefix = null, fullCommand = cmd,
            )
        )
    }

    @Test
    fun fullCommandGrant_blankCommandIsIgnored() {
        // 空命令不能变成一个「万能 key」：不传 fullCommand 就等于不按整条授权
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, setOf(ApprovalPolicy.fullKey("sh", Risk.HIGH, "x")), noSession,
                commandPrefix = null, fullCommand = "",
            )
        )
        // 空串的 hash 也是空串，不该被误当成合法 key
        assertEquals("", ApprovalPolicy.commandHash("   "))
    }

    @Test
    fun commandHash_stableAndCaseSensitive() {
        val a = ApprovalPolicy.commandHash("ls -la")
        val b = ApprovalPolicy.commandHash("  ls -la  ")   // 首尾空白会被 trim，等价
        assertEquals(a, b)
        assertEquals(16, a.length)
        // 大小写敏感（shell 里大小写有含义）
        assertTrue(ApprovalPolicy.commandHash("LS -la") != a)
        // 确定性：同输入同输出（跨进程重启后 key 必须还能命中）
        assertEquals(a, ApprovalPolicy.commandHash("ls -la"))
    }

    @Test
    fun fullKey_doesNotCollideWithPrefixKey() {
        // 两种 key 不能撞：前缀是 2 个词，整条是 16 位 hash
        val pk = ApprovalPolicy.prefixKey("sh", Risk.HIGH, "npm install")
        val fk = ApprovalPolicy.fullKey("sh", Risk.HIGH, "npm install -g foo")
        assertTrue(pk != fk)
        assertFalse(pk.startsWith("${ ApprovalPolicy.key("sh", Risk.HIGH) }#full:"))
        // 用整条授权放行时，前缀 key 的存在不该让判断变形
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, setOf(pk), noSession,
                commandPrefix = "npm install", fullCommand = null,
            )
        )
    }
}
