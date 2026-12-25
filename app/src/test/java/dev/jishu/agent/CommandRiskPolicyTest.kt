package dev.jishu.agent

import dev.jishu.agent.core.CommandRiskPolicy
import dev.jishu.agent.core.Risk
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * shell 风险分级单测。
 *
 * 这段决定「弹不弹窗」：判严了每条命令都要点一次（1432~1434 的教训：
 * root_default=true 时 ls/cat/sed 全是 HIGH，用户被逼着一条条点「总是允许」，
 * 「已授权」列表涨到十几条）；判宽了 rm -rf / 会静默执行。两头都要钉住。
 */
class CommandRiskPolicyTest {

    @Test
    fun ordinaryCommands_areMedium() {
        // 日常命令一律 MEDIUM（自动批准档位 >= 1 时直接放行，不打扰用户）
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("ls -la"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("cat foo.txt"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("cd /data && sed -n '1,60p' x.kt"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("grep -rn foo ."))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo hi && python3 -c \"print(1)\""))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("git status"))
    }

    @Test
    fun emptyCommand_isMedium() {
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor(""))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("   "))
    }

    @Test
    fun destructiveCommands_areHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /*"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("mkfs.ext4 /dev/block/sda"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("dd if=/dev/zero of=/dev/block/sda"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm uninstall com.example"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm clear com.example"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("settings put system screen_brightness 0"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("am force-stop com.foo"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("fastboot flash boot boot.img"))
    }

    @Test
    fun leastPrivilegeHighPatterns_areUpgraded() {
        // LeastPrivilege 那批不可逆模式也要抬到 HIGH（它自带的正则）
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setprop persist.sys.foo 1"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -R 777 /data/app"))
    }

    @Test
    fun destructiveMatchIsCaseInsensitive() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("PM UNINSTALL com.x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("REBOOT"))
    }

    @Test
    fun rmWithoutDangerousForm_staysMedium() {
        // 普通 rm 不该每条都弹窗：只有 `rm -rf /` 那种才 HIGH
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm /tmp/x.log"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm -rf /sdcard/tmp/foo"))
    }
}
