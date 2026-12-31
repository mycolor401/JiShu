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
    fun trulyDestructiveCommands_areHigh() {
        // 真破坏性那一小撮：删根/家目录/系统分区、写块设备、格式化、刷机、重启
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /*"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf ~"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /sdcard"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /system"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("mkfs.ext4 /dev/block/sda"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("dd if=/dev/zero of=/dev/block/sda"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("shutdown"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("fastboot flash boot boot.img"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setprop persist.sys.foo 1"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm uninstall com.android.settings"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("locksettings set-pin 1234"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo x && rm -rf /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cp evil.so /system/lib64/"))
    }

    @Test
    fun ordinaryHighRisk_downgradedToMedium() {
        // 普通高危降 MEDIUM：可前缀记住，折中档放行（旧口径这些全是 HIGH 逐字记）
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("pm uninstall com.example"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("pm clear com.example"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("settings put system screen_brightness 0"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("am force-stop com.foo"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("chmod -R 777 /data/app"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("setprop debug.foo 1"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("pm install -r /sdcard/a.apk"))
        // 参数里出现危险词不算命令本身危险
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("grep -rn reboot ."))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo flash done"))
    }

    @Test
    fun destructiveMatchIsCaseInsensitive() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("PM UNINSTALL com.android.x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("REBOOT"))
    }

    @Test
    fun rmWithoutDangerousForm_staysMedium() {
        // 普通 rm 不该每条都弹窗：只有 `rm -rf /` 那种才 HIGH
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm /tmp/x.log"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm -rf /sdcard/tmp/foo"))
    }

    @Test
    fun destructiveBypassSamples_areHigh() {
        // 引号目标 / 长选项 / -- 分隔
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf \"/\""))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf \"\$HOME\""))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm --recursive --force /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf -- /system"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm /system/bin/sh"))
        // 写系统路径的单件操作
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("ln -sf /tmp/x /system/bin/x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("touch /system/etc/evil"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("mkdir /vendor/evil"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x > /system/etc/hosts"))
        // 包装头
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("su -c reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("busybox reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sudo reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cmd power reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setprop sys.powerctl reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo \$(rm -rf /)"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("ls & rm -rf /"))
        // 系统/OEM 应用禁用清数据
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm disable com.android.settings"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm clear com.android.systemui"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm uninstall android"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm uninstall com.miui.securitycenter"))
        // 普通对应物仍 MEDIUM
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm -rf /sdcard/tmp/foo"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("touch /sdcard/evil"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("pm clear com.example.app"))
    }
}
