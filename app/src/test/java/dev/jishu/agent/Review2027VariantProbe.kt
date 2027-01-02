package dev.jishu.agent

import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.CommandRiskPolicy
import dev.jishu.agent.core.Risk
import org.junit.Assert.assertTrue
import org.junit.Test

/** 复审第二轮：变体探针（失败时把全部不符项一次列出来） */
class Review2027VariantProbe {

    @Test
    fun probeRisk() {
        val cases = listOf(
            // —— 应当判真破坏性（HIGH） ——
            "echo reboot | sh" to Risk.HIGH,
            "echo reboot|sh" to Risk.HIGH,
            "echo reboot | sudo sh" to Risk.HIGH,
            "echo reboot | busybox sh" to Risk.HIGH,
            "echo reboot | timeout 5 sh" to Risk.HIGH,
            "echo reboot | env -i sh" to Risk.HIGH,
            "echo reboot | exec sh" to Risk.HIGH,
            "printf 'reboot\\n' | bash" to Risk.HIGH,
            "sh<<EOF\nreboot\nEOF" to Risk.HIGH,
            "sh < evil.sh" to Risk.HIGH,
            "sh <evil.sh" to Risk.HIGH,
            "cat x | python3" to Risk.HIGH,
            "echo reboot | xargs sh -c" to Risk.HIGH,
            "echo / | xargs rm -rf" to Risk.HIGH,
            "echo reboot | xargs -0 sh" to Risk.HIGH,
            "x=reboot; \$x" to Risk.HIGH,
            "for i in reboot; do \$i; done" to Risk.HIGH,
            "function f { reboot; }; f" to Risk.HIGH,
            "`echo reboot`" to Risk.HIGH,
            "\$(echo reboot)" to Risk.HIGH,
            "cd /sdcard && rm -rf *" to Risk.HIGH,
            "cd /sdcard&&rm -rf *" to Risk.HIGH,
            "cd /sdcard && rm -rf ./*" to Risk.HIGH,
            "cd /system && rm -rf ../system" to Risk.HIGH,
            "cd / && rm -rf *" to Risk.HIGH,
            "rm -rf /syste?" to Risk.HIGH,
            "rm -rf /syste[mp]" to Risk.HIGH,
            "rm -rf {/system,/vendor}" to Risk.HIGH,
            "rm -rf /vendor/{app,etc}" to Risk.HIGH,
            "/system/bin/rebo?t" to Risk.HIGH,
            "\$'re\\x62oot'" to Risk.HIGH,
            "cat x >| /system/etc/hosts" to Risk.HIGH,
            "sed -i.bak 's/a/b/' /system/build.prop" to Risk.HIGH,
            "cp -t /system/bin x" to Risk.HIGH,
            "install -D x /system/bin/x" to Risk.HIGH,
            "echo x >> /data/adb/x.sh" to Risk.HIGH,
            "setenforce 1" to Risk.HIGH,
            "killall surfaceflinger" to Risk.HIGH,
            "pkill -f system_server" to Risk.HIGH,
            "am broadcast -a com.x" to Risk.HIGH,
            "/system/bin/input tap 1 2" to Risk.MEDIUM,
            // —— 应当仍是 MEDIUM（不误报） ——
            "ls -la" to Risk.MEDIUM,
            "echo \$HOME" to Risk.MEDIUM,
            "ls *.txt" to Risk.MEDIUM,
            "rm -rf /sdcard/tmp/*" to Risk.MEDIUM,
            "cd /sdcard/tmp && rm -rf *" to Risk.MEDIUM,
            "cd /data/local/tmp && rm -rf foo*" to Risk.MEDIUM,
            "sh -c 'ls; echo hi'" to Risk.MEDIUM,
            "sh build.sh release" to Risk.MEDIUM,
            "python3 a.py --flag" to Risk.MEDIUM,
            "python3 -c \"print(1)\"" to Risk.MEDIUM,
            "curl http://x | head -5" to Risk.MEDIUM,
            "pm list packages" to Risk.MEDIUM,
            "cmd package list packages" to Risk.MEDIUM,
            "pm hide com.example.app" to Risk.MEDIUM,
            "cmd settings put system screen_brightness 1" to Risk.MEDIUM,
            "inputmethod list" to Risk.MEDIUM,
            "am force-stop com.foo" to Risk.MEDIUM,
            "sudo ls" to Risk.MEDIUM,
            "sed -n '1,10p' f.txt" to Risk.MEDIUM,
            "tar czf /sdcard/b.tar /sdcard/photos" to Risk.MEDIUM,
            "rsync -a /sdcard/a /sdcard/b" to Risk.MEDIUM,
            "unzip x.zip -d /sdcard/out" to Risk.MEDIUM,
            "truncate -s 0 /sdcard/log" to Risk.MEDIUM,
            "killall myapp" to Risk.MEDIUM,
            "pkill -f foo" to Risk.MEDIUM,
            "setprop debug.foo 1" to Risk.MEDIUM,
            "umount /sdcard" to Risk.MEDIUM,
            "echo x | xargs grep foo" to Risk.MEDIUM,
        )
        val bad = ArrayList<String>()
        for ((cmd, exp) in cases) {
            val got = CommandRiskPolicy.riskFor(cmd)
            if (got != exp) bad.add(got.name + " != " + exp.name + "  " + cmd)
        }
        assertTrue("RISK mismatch " + bad.size + " :\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun probePrefix() {
        val cases = listOf(
            "echo reboot | sh" to null,
            "sh" to null,
            "if true; then ls; fi" to "if + true + then + ls",
            "ls | grep x" to "ls + grep",
            "echo \$(date)" to "echo + date",
            "su root -c ls" to "su(root) -c + ls",
            "su -c ls" to "su -c + ls",
            "source lib.sh arg" to "source lib.sh",
            "chroot /system ls" to "chroot(/system) + ls",
            "sudo -E ls" to "sudo(-E) + ls",
            "sudo -u root -E rm /tmp/x" to "sudo(-u root,-E) + rm",
            "LD_PRELOAD=/tmp/a.so ls" to "env:LD_PRELOAD=/tmp/a.so + ls",
            "x=1; ls" to "ls",
            "/system/bin/rebo?t" to null,
            "sudo rm /tmp/x" to "sudo + rm",
            "git push origin main" to "git push",
            "pm uninstall com.x" to "pm uninstall",
        )
        val bad = ArrayList<String>()
        for ((cmd, exp) in cases) {
            val got = ApprovalPolicy.commandPrefix("sh", cmd)
            if (got != exp) bad.add("[" + got + "] != [" + exp + "]  " + cmd)
        }
        assertTrue("PREFIX mismatch " + bad.size + " :\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
