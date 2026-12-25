package dev.jishu.agent

import dev.jishu.agent.core.LeastPrivilege
import dev.jishu.agent.core.PathVerdict
import dev.jishu.agent.core.CommandRisk
import org.junit.Assert.*
import org.junit.Test

/** 最小权限判定单测。 */
class LeastPrivilegeTest {

    @Test
    fun appPrivate_allowBoth() {
        assertEquals(
            PathVerdict.ALLOW,
            LeastPrivilege.checkPath("/data/user/0/dev.jishu.agent/files/x", write = true),
        )
        assertEquals(
            PathVerdict.ALLOW,
            LeastPrivilege.checkPath("/sdcard/Android/data/dev.jishu.agent/files/memory.json", write = true),
        )
    }

    @Test
    fun systemPaths_deny() {
        assertEquals(PathVerdict.DENY, LeastPrivilege.checkPath("/system/framework/x", write = false))
        assertEquals(PathVerdict.DENY, LeastPrivilege.checkPath("/data/system/users/0.xml", write = true))
        assertEquals(PathVerdict.DENY, LeastPrivilege.checkPath("/proc/self/mem", write = false))
    }

    @Test
    fun otherAppPrivate_deny() {
        assertEquals(
            PathVerdict.DENY,
            LeastPrivilege.checkPath("/data/user/0/com.tencent.mm/databases/x", write = false),
        )
    }

    @Test
    fun externalStorage_writeNeedsApproval() {
        assertEquals(
            PathVerdict.NEED_APPROVAL,
            LeastPrivilege.checkPath("/sdcard/Download/a.apk", write = true),
        )
        assertEquals(
            PathVerdict.ALLOW,
            LeastPrivilege.checkPath("/sdcard/Download/a.apk", write = false),
        )
    }

    @Test
    fun blankPath_deny() {
        assertEquals(PathVerdict.DENY, LeastPrivilege.checkPath("", write = false))
    }

    @Test
    fun commandHighRisk() {
        assertEquals(CommandRisk.HIGH, LeastPrivilege.classifyCommand("rm -rf /"))
        assertEquals(CommandRisk.HIGH, LeastPrivilege.classifyCommand("mkfs.ext4 /dev/sda1"))
        assertEquals(CommandRisk.HIGH, LeastPrivilege.classifyCommand("reboot"))
        assertTrue(LeastPrivilege.shouldBlock("dd if=/zero of=/dev/block/mmcblk0"))
    }

    @Test
    fun commandMediumRisk() {
        assertEquals(CommandRisk.MEDIUM, LeastPrivilege.classifyCommand("settings put system brightness 128"))
        assertEquals(CommandRisk.MEDIUM, LeastPrivilege.classifyCommand("pm install -r /sdcard/a.apk"))
        assertFalse(LeastPrivilege.shouldBlock("settings put system brightness 128"))
    }

    @Test
    fun commandLowRisk() {
        assertEquals(CommandRisk.LOW, LeastPrivilege.classifyCommand("ls -la /sdcard"))
        assertEquals(CommandRisk.LOW, LeastPrivilege.classifyCommand("echo hello"))
        assertFalse(LeastPrivilege.shouldBlock("ls -la"))
    }
}
