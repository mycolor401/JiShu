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
        // 用未收窄的工具验「会话级放行」：build_apk/ui_action 等已收窄到类别授权，
        // 整工具 key 不再算数（见 allowToolLevelGrant 的注释）。
        val key = ApprovalPolicy.key("some_tool", Risk.HIGH)
        val session = mapOf(key to true)
        assertFalse(ApprovalPolicy.needApproval("some_tool", Risk.HIGH, 0, noAllow, session))
        assertTrue(ApprovalPolicy.needApproval("some_tool", Risk.MEDIUM, 0, noAllow, session))
    }

    /** 会话里「拒绝」不能变成永久放行 */
    @Test
    fun sessionDeny_isNotAllow() {
        val key = ApprovalPolicy.key("some_tool", Risk.HIGH)
        val session = mapOf(key to false)
        assertTrue(ApprovalPolicy.needApproval("some_tool", Risk.HIGH, 0, noAllow, session))
    }

    @Test
    fun keyFormat_isStable() {
        assertEquals("shell#HIGH", ApprovalPolicy.key("shell", Risk.HIGH))
    }

    // ---- 命令前缀授权（1429）：放行一条命令不该等于放开整个 sh ----

    @Test
    fun prefix_subcommandToolsTakeTwoWords_othersTakeHead() {
        assertEquals("npm install", ApprovalPolicy.commandPrefix("sh", "npm install -g foo"))
        assertEquals("pm list", ApprovalPolicy.commandPrefix("sh", "pm list packages"))
        assertEquals("git push", ApprovalPolicy.commandPrefix("sh", "git push origin main"))
        // 非子命令型只取命令头：换参数/文件名同前缀，不再重弹
        assertEquals("ls", ApprovalPolicy.commandPrefix("sh", "  ls  -l  "))
        assertEquals("python3", ApprovalPolicy.commandPrefix("sh", "python3 a.py --flag"))
        assertEquals("python3", ApprovalPolicy.commandPrefix("sh", "python3 b.py"))
        // 命令类工具都给前缀（旧版只有 sh，sys_ctl/bg 只能逐字记）
        assertEquals("settings put", ApprovalPolicy.commandPrefix("sys_ctl", "settings put system x 1"))
        assertEquals("npm install", ApprovalPolicy.commandPrefix("bg", "npm install foo"))
    }

    @Test
    fun prefix_compoundSegmentsJoined_cdIgnored() {
        // 复合命令按段拼前缀，cd 段不计（换目录不重弹），段序列变了才重弹
        assertEquals(
            "python3 + grep",
            ApprovalPolicy.commandPrefix("sh", "cd /x && python3 a.py | grep err"),
        )
        assertEquals(
            "python3 + grep",
            ApprovalPolicy.commandPrefix("sh", "cd /other && python3 b.py | grep warn"),
        )
        assertEquals("echo", ApprovalPolicy.commandPrefix("sh", "echo x > /data/x"))
        // 未知命令默认走前缀档，不默认逐字
        assertEquals("somecmd + othercmd", ApprovalPolicy.commandPrefix("sh", "somecmd a; othercmd b"))
    }

    @Test
    fun prefix_nullOnlyForTrulyDestructive() {
        // 真破坏性不给前缀，只能单条记
        assertNull(ApprovalPolicy.commandPrefix("sh", "rm -rf /"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "npm install && rm -rf ~"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "reboot"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "mkfs.ext4 /dev/block/sda"))
        // 普通高危给前缀：卸载普通应用、删普通目录、写设置
        assertEquals("pm uninstall", ApprovalPolicy.commandPrefix("sh", "pm uninstall com.x"))
        assertEquals("rm", ApprovalPolicy.commandPrefix("sh", "rm -rf /data/x"))
        assertEquals("settings put", ApprovalPolicy.commandPrefix("sh", "settings put system x 1"))
        // 非命令类工具、空命令
        assertNull(ApprovalPolicy.commandPrefix("write", "npm install"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "   "))
    }

    @Test
    fun normalize_whitespaceAndOperators_unifyQuotedKept() {
        assertEquals(
            ApprovalPolicy.normalizeCommand("cd /x && python3 a.py"),
            ApprovalPolicy.normalizeCommand("  cd   /x&&  python3   a.py ; "),
        )
        // 换行是命令分隔不是空白：echo 一行与 echo 换行 rm 绝不能同 key
        assertTrue(
            ApprovalPolicy.normalizeCommand("echo rm -rf /") !=
                ApprovalPolicy.normalizeCommand("echo\nrm -rf /")
        )
        assertEquals(
            ApprovalPolicy.normalizeCommand("echo hi ; ls"),
            ApprovalPolicy.normalizeCommand("echo hi\nls"),
        )
        assertEquals("echo hi > /tmp/x", ApprovalPolicy.normalizeCommand("echo hi>/tmp/x"))
        // 引号内空白是内容，不能规范化掉
        assertTrue(
            ApprovalPolicy.normalizeCommand("echo \"a  b\"") !=
                ApprovalPolicy.normalizeCommand("echo \"a b\"")
        )
    }

    @Test
    fun legacyPrefixAndFullGrants_stillMatch() {
        // 旧两词前缀记录（ls -l）升级后继续生效
        val legacyPk = ApprovalPolicy.prefixKey("sh", Risk.MEDIUM, "ls -l")
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.MEDIUM, 0, setOf(legacyPk), noSession,
                commandPrefix = ApprovalPolicy.commandPrefix("sh", "ls -l /sdcard"),
                legacyCommandPrefix = ApprovalPolicy.legacyCommandPrefix("sh", "ls -l /sdcard"),
            )
        )
        // 旧逐字记录（trim 原文哈希）继续生效，且空白差异的新写法也命中规范化 key
        val cmd = "cd /x && python3 -c \"import json\""
        val legacyFk = ApprovalPolicy.legacyFullKey("sh", Risk.MEDIUM, cmd)
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.MEDIUM, 0, setOf(legacyFk), noSession, fullCommand = cmd,
            )
        )
        val normalizedFk = ApprovalPolicy.fullKey("sh", Risk.HIGH, "rm  -rf   /")
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, setOf(normalizedFk), noSession,
                fullCommand = "rm -rf /",
            )
        )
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
        // 已收窄到类别授权的工具整工具不给（旧 ui_action#HIGH 记录随之失效）
        assertFalse(ApprovalPolicy.allowToolLevelGrant("build_apk", Risk.HIGH))
        assertFalse(ApprovalPolicy.allowToolLevelGrant("ui_action", Risk.HIGH))
        // 未收窄的工具照旧
        assertTrue(ApprovalPolicy.allowToolLevelGrant("some_tool", Risk.HIGH))
        // 命令类工具全风险禁整工具：bg#MEDIUM/sh#MEDIUM 裸 key 是活口
        assertFalse(ApprovalPolicy.allowToolLevelGrant("sh", Risk.MEDIUM))
        assertFalse(ApprovalPolicy.allowToolLevelGrant("bg", Risk.MEDIUM))
        assertFalse(ApprovalPolicy.allowToolLevelGrant("sys_ctl", Risk.MEDIUM))
        // 旧裸记录不放行且列表标注失效
        assertTrue(
            ApprovalPolicy.needApproval(
                "bg", Risk.MEDIUM, 0,
                setOf(ApprovalPolicy.key("bg", Risk.MEDIUM)), noSession,
            )
        )
        assertTrue(ApprovalPolicy.describeKey("bg#MEDIUM").contains("已失效"))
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
        // 未收窄工具的旧白名单条目不受影响
        val other = setOf(ApprovalPolicy.key("some_tool", Risk.HIGH))
        assertFalse(ApprovalPolicy.needApproval("some_tool", Risk.HIGH, 0, other, noSession))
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
        // 改参数就要重新问；纯空白差异经规范化后视为同一条
        val modified = cmd.replace("import json", "import os")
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

    @Test
    fun prefix_hardeningBypassSamples() {
        // 单 & 后台夹带：后半段计入前缀
        assertEquals("ls + grep", ApprovalPolicy.commandPrefix("sh", "ls & grep x f"))
        // 命令替换内层计入
        assertEquals("echo + date", ApprovalPolicy.commandPrefix("sh", "echo \$(date)"))
        assertEquals("echo + cat", ApprovalPolicy.commandPrefix("sh", "echo `cat /etc/hosts`"))
        // sudo 不剥：与裸命令不同授权
        assertEquals("sudo + rm", ApprovalPolicy.commandPrefix("sh", "sudo rm /tmp/x"))
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "sudo rm /tmp/x") !=
                ApprovalPolicy.commandPrefix("sh", "rm /tmp/x")
        )
        // 路径型命令头不与裸名同授权
        assertEquals(
            "/data/local/tmp/evil/ls",
            ApprovalPolicy.commandPrefix("sh", "/data/local/tmp/evil/ls -la"),
        )
        // 全局参数跳过取子命令
        assertEquals("git push", ApprovalPolicy.commandPrefix("sh", "git -C /repo push origin main"))
        assertEquals("adb shell", ApprovalPolicy.commandPrefix("sh", "adb -s emulator-5554 shell ls"))
        assertEquals("pm uninstall", ApprovalPolicy.commandPrefix("sh", "pm --user 0 uninstall com.x"))
        // 执行器带内层，不给一词前缀
        // xargs 内层 rm/sh/eval 的目标由 stdin 补 → 判真破坏性，不给前缀（复审 P0-3）
        assertNull(ApprovalPolicy.commandPrefix("sh", "xargs rm -f"))
        assertEquals("xargs + grep", ApprovalPolicy.commandPrefix("sh", "xargs grep foo"))
        assertEquals("find-exec + rm", ApprovalPolicy.commandPrefix("sh", "find . -exec rm {} ;"))
        assertEquals("find-delete", ApprovalPolicy.commandPrefix("sh", "find /tmp/x -delete"))
        assertEquals("sh build.sh", ApprovalPolicy.commandPrefix("sh", "sh build.sh release"))
        assertEquals("su -c + ls", ApprovalPolicy.commandPrefix("sh", "su -c ls"))
        // 环境赋值计入（变量名 + 取值都绑：复审 P1）
        assertEquals(
            "env:LD_PRELOAD=/tmp/evil.so + ls",
            ApprovalPolicy.commandPrefix("sh", "LD_PRELOAD=/tmp/evil.so ls"),
        )
        // 重定向写系统路径是真破坏性，不给前缀
        assertNull(ApprovalPolicy.commandPrefix("sh", "cat x > /system/etc/hosts"))
    }

    @Test
    fun destructive_legacyPrefixDoesNotPass() {
        // 旧版 HIGH 前缀记录（chmod -R）不能放行真破坏性命令
        val legacyPk = ApprovalPolicy.prefixKey("sh", Risk.HIGH, "chmod -R")
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0, setOf(legacyPk), noSession,
                commandPrefix = null,
                fullCommand = "chmod -R 777 /system",
                legacyCommandPrefix = "chmod -R",
            )
        )
        // 非命令工具借 command 字段的单条记录不生效
        val fk = ApprovalPolicy.fullKey("build_apk", Risk.HIGH, "x")
        assertTrue(
            ApprovalPolicy.needApproval(
                "build_apk", Risk.HIGH, 0, setOf(fk), noSession, fullCommand = "x",
            )
        )
    }

    @Test
    fun prefix_keywordWrapperAndDumpsysGranularity() {
        assertEquals(
            "sudo(-u root) + rm",
            ApprovalPolicy.commandPrefix("sh", "sudo -u root rm /tmp/x"),
        )
        assertEquals(
            "env(-u FOO) + ls",
            ApprovalPolicy.commandPrefix("sh", "env -u FOO ls"),
        )
        // xargs 内层 rm 的目标来自 stdin，判真破坏性 → 不给前缀
        assertNull(ApprovalPolicy.commandPrefix("sh", "xargs -I {} rm {}"))
        assertEquals(
            "sh -c + ls",
            ApprovalPolicy.commandPrefix("sh", "sh -lc ls"),
        )
        assertEquals("time + ls", ApprovalPolicy.commandPrefix("sh", "time ls"))
        assertEquals("setsid + ls", ApprovalPolicy.commandPrefix("sh", "setsid ls"))
        assertEquals(
            "diff + ls",
            ApprovalPolicy.commandPrefix("sh", "diff <(ls) x"),
        )
        // dumpsys 服务+子命令粒度：battery 授权不放行 deviceidle 写操作
        assertEquals(
            "dumpsys battery",
            ApprovalPolicy.commandPrefix("sh", "dumpsys battery"),
        )
        assertEquals(
            "dumpsys deviceidle whitelist",
            ApprovalPolicy.commandPrefix("sh", "dumpsys deviceidle whitelist +com.x"),
        )
        assertEquals(
            "dumpsys batterystats --reset",
            ApprovalPolicy.commandPrefix("sh", "dumpsys batterystats --reset"),
        )
        // 关键字段：then 段内层计入，fi 段不计
        assertEquals(
            "if + true + then + ls",
            ApprovalPolicy.commandPrefix("sh", "if true; then ls; fi"),
        )
    }

    @Test
    fun normalize_commentAndHeredoc() {
        // 改注释不换 key；heredoc 正文不同换 key、正文换行不作分隔
        assertEquals(
            ApprovalPolicy.normalizeCommand("echo hi # one"),
            ApprovalPolicy.normalizeCommand("echo hi # two"),
        )
        assertTrue(
            ApprovalPolicy.normalizeCommand("cat <<EOF\na\nEOF") !=
                ApprovalPolicy.normalizeCommand("cat <<EOF\nb\nEOF")
        )
        assertTrue(
            ApprovalPolicy.normalizeCommand("echo \"a\\\" ; ls\"") !=
                ApprovalPolicy.normalizeCommand("echo \"a\\\" ; rm\"")
        )
    }

    @Test
    fun sysCtlShadowField_changesGrant() {
        // cmd 前缀批过之后，verify_cmd 换命令不能借道
        val (approvedPrefix, _) = ApprovalPolicy.sysCtlGrant(
            "settings put system x 1", "", root = true,
        )
        val (shadowPrefix, shadowFull) = ApprovalPolicy.sysCtlGrant(
            "settings put system x 1", "pm uninstall com.example", root = true,
        )
        val pk = ApprovalPolicy.prefixKey("sys_ctl", Risk.HIGH, approvedPrefix!!)
        assertTrue(
            ApprovalPolicy.needApproval(
                "sys_ctl", Risk.HIGH, 0, setOf(pk), noSession,
                commandPrefix = shadowPrefix,
                fullCommand = shadowFull,
            )
        )
        // cmd 未闭合 heredoc 吞不掉 verify：verify 破坏性时无前缀
        val (heredocPrefix, _) = ApprovalPolicy.sysCtlGrant(
            "cat <<EOF\nhi", "reboot", root = true,
        )
        assertNull(heredocPrefix)
        // 路径型包装头内层计入，不一词碰撞
        assertEquals(
            "/usr/bin/sudo + ls",
            ApprovalPolicy.commandPrefix("sh", "/usr/bin/sudo ls"),
        )
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "/usr/bin/sudo ls") !=
                ApprovalPolicy.commandPrefix("sh", "/usr/bin/sudo pm uninstall com.x")
        )
        // 段头重定向剥掉看内层
        assertEquals(
            "ls",
            ApprovalPolicy.commandPrefix("sh", ">/tmp/x ls"),
        )
    }

    @Test
    fun sysCtlCommentSwallow_cannotSwapVerify() {
        // cmd 以注释结尾时，verify 不能被注释吞掉进同一单条键：
        // 批过 verify=settings get，换 verify=rm -rf / 必须重新问。
        val (_, approvedFull) = ApprovalPolicy.sysCtlGrant(
            "settings put system x 1 #", "settings get system x", root = true,
        )
        val (shadowPrefix, shadowFull) = ApprovalPolicy.sysCtlGrant(
            "settings put system x 1 #", "rm -rf /", root = true,
        )
        assertNull(shadowPrefix)
        assertTrue(
            ApprovalPolicy.normalizeCommand(approvedFull) !=
                ApprovalPolicy.normalizeCommand(shadowFull)
        )
        val fk = ApprovalPolicy.fullKey("sys_ctl", Risk.HIGH, approvedFull)
        assertTrue(
            ApprovalPolicy.needApproval(
                "sys_ctl", Risk.HIGH, 0, setOf(fk), noSession,
                commandPrefix = shadowPrefix,
                fullCommand = shadowFull,
            )
        )
        // 未闭合引号/heredoc 同理吞不掉 verify
        for (cmd in listOf("echo 'x", "cat <<EOF\nhi")) {
            val (_, okFull) = ApprovalPolicy.sysCtlGrant(cmd, "settings get system x", root = true)
            val (_, badFull) = ApprovalPolicy.sysCtlGrant(cmd, "rm -rf /", root = true)
            assertTrue(
                ApprovalPolicy.normalizeCommand(okFull) !=
                    ApprovalPolicy.normalizeCommand(badFull)
            )
            assertTrue(
                ApprovalPolicy.needApproval(
                    "sys_ctl", Risk.HIGH, 0,
                    setOf(ApprovalPolicy.fullKey("sys_ctl", Risk.HIGH, okFull)),
                    noSession,
                    fullCommand = badFull,
                )
            )
        }
    }

    @Test
    fun rootAndWorkdir_inGrantKey() {
        // 批非 root 前缀，换 root 同前缀必须重新问；反之亦然
        val plain = ApprovalPolicy.markedPrefix("ls", root = false)
        val rooted = ApprovalPolicy.markedPrefix("ls", root = true)
        assertEquals("ls", plain)
        assertTrue(plain != rooted)
        val pk = ApprovalPolicy.prefixKey("sh", Risk.MEDIUM, plain!!)
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.MEDIUM, 0, setOf(pk), noSession,
                commandPrefix = rooted,
                fullCommand = ApprovalPolicy.markedCommand("ls", root = true),
            )
        )
        assertFalse(
            ApprovalPolicy.needApproval(
                "sh", Risk.MEDIUM, 0, setOf(pk), noSession,
                commandPrefix = plain,
                fullCommand = ApprovalPolicy.markedCommand("ls", root = false),
            )
        )
        // 单条真破坏性：批非 root rm -rf /，换 root 不能借道
        val plainFull = ApprovalPolicy.markedCommand("rm -rf /", root = false)
        val rootFull = ApprovalPolicy.markedCommand("rm -rf /", root = true)
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0,
                setOf(ApprovalPolicy.fullKey("sh", Risk.HIGH, plainFull)),
                noSession,
                fullCommand = rootFull,
            )
        )
        // workdir 进键：换目录前缀不同
        assertTrue(
            ApprovalPolicy.markedPrefix("rm", root = false, workdir = "/data/a") !=
                ApprovalPolicy.markedPrefix("rm", root = false, workdir = "/data/b")
        )
        assertEquals(
            "rm",
            ApprovalPolicy.markedPrefix("rm", root = false, workdir = ""),
        )
        // 标记不可伪造：非 root 命令自带同名 env 前缀，
        // 其前缀/单条键与真 root 标记形必须不同
        val forgedPrefix = ApprovalPolicy.markedPrefix(
            ApprovalPolicy.commandPrefix("sh", "JISHU_ROOT=1 rm x"),
            root = false,
        )
        val trueRootPrefix = ApprovalPolicy.markedPrefix(
            ApprovalPolicy.commandPrefix("sh", "rm x"),
            root = true,
        )
        assertTrue(forgedPrefix != trueRootPrefix)
        val forgedFull = ApprovalPolicy.markedCommand("JISHU_ROOT=1 rm -rf /", root = false)
        assertTrue(
            ApprovalPolicy.needApproval(
                "sh", Risk.HIGH, 0,
                setOf(ApprovalPolicy.fullKey("sh", Risk.HIGH, forgedFull)),
                noSession,
                fullCommand = rootFull,
            )
        )
        // 空命令不产生标记形单条键
        assertEquals("", ApprovalPolicy.markedCommand("", root = true, workdir = "/data/a"))
        // 提权包装头的前缀身份区分：批普通形不能放行提权形
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "setpriv ls") !=
                ApprovalPolicy.commandPrefix("sh", "setpriv --reuid=0 ls")
        )
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "unshare ls") !=
                ApprovalPolicy.commandPrefix("sh", "unshare -r ls")
        )
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "sg users -c ls") !=
                ApprovalPolicy.commandPrefix("sh", "sg root -c ls")
        )
    }

    @Test
    fun review2027_prefixBindings() {
        // su -c 绑目标用户（复审 P1）
        assertEquals("su(root) -c + ls", ApprovalPolicy.commandPrefix("sh", "su root -c ls"))
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "su shell -c ls") !=
                ApprovalPolicy.commandPrefix("sh", "su root -c ls")
        )
        // source/. 绑脚本名
        assertEquals("source lib.sh", ApprovalPolicy.commandPrefix("sh", "source lib.sh"))
        assertEquals(". lib.sh", ApprovalPolicy.commandPrefix("sh", ". lib.sh"))
        // env 值进前缀
        assertEquals(
            "env:LD_PRELOAD=/tmp/evil.so + ls",
            ApprovalPolicy.commandPrefix("sh", "LD_PRELOAD=/tmp/evil.so ls"),
        )
        // chroot 绑根目录
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "chroot /system ls") !=
                ApprovalPolicy.commandPrefix("sh", "chroot / ls")
        )
        // sudo -E 与裸 sudo 不同授权
        assertEquals("sudo(-E) + ls", ApprovalPolicy.commandPrefix("sh", "sudo -E ls"))
        assertTrue(
            ApprovalPolicy.commandPrefix("sh", "sudo -E ls") !=
                ApprovalPolicy.commandPrefix("sh", "sudo ls")
        )
        // 空前缀段不再被丢弃：裸 sh / 管道喂 sh 整条不给前缀
        assertNull(ApprovalPolicy.commandPrefix("sh", "echo reboot | sh"))
        assertNull(ApprovalPolicy.commandPrefix("sh", "sh"))
        // 普通复合命令的前缀不受影响
        assertEquals("if + true + then + ls", ApprovalPolicy.commandPrefix("sh", "if true; then ls; fi"))
    }
}
