package dev.jishu.agent

import dev.jishu.agent.core.TarPath
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * tar 条目路径安全单测。
 *
 * 这段判错 = 解压不可信归档时能以 App（或 root）身份往任意路径写文件，
 * 所以正常条目、越界条目、真实环境包里那批「容器内绝对软链」三头都要钉住。
 */
class TarPathTest {

    @Test
    fun normalEntryNames_areSafe() {
        assertTrue(TarPath.isSafeEntryName("bin/bash"))
        assertTrue(TarPath.isSafeEntryName("./usr/lib/x.so"))
        assertTrue(TarPath.isSafeEntryName("etc/ssl/certs/a.pem"))
        // 名字里含 .. 但不是一个路径段（如 a..b）不能误杀
        assertTrue(TarPath.isSafeEntryName("usr/lib/a..b.so"))
        // 空条目由调用方跳过，不算越界
        assertTrue(TarPath.isSafeEntryName(""))
    }

    @Test
    fun absoluteEntryNames_areRejected() {
        // Java 的 File(parent, "/x") 会忽略 parent 直接指向 /x，必须挡
        assertFalse(TarPath.isSafeEntryName("/etc/passwd"))
        assertFalse(TarPath.isSafeEntryName("/system/xbin/x"))
        assertFalse(TarPath.isSafeEntryName("\\windows\\system32"))
    }

    @Test
    fun dotDotEntryNames_areRejected() {
        assertFalse(TarPath.isSafeEntryName("../escape"))
        assertFalse(TarPath.isSafeEntryName("usr/../../escape"))
        assertFalse(TarPath.isSafeEntryName("a/b/../../../x"))
    }

    @Test
    fun nullByteInName_isRejected() {
        assertFalse(TarPath.isSafeEntryName("bin/bas\u0000h"))
    }

    // ---- 软链目标（容器语义） ----

    @Test
    fun absoluteSymlinkTargets_areInsideRoot() {
        // 真实环境包里这批（1391 个）在 chroot 里就是 rootfs 根内路径，必须放行
        assertTrue(TarPath.symlinkStaysInRoot("dev/fd", "/proc/self/fd"))
        assertTrue(TarPath.symlinkStaysInRoot("etc/alternatives/awk", "/usr/bin/mawk"))
        assertTrue(TarPath.symlinkStaysInRoot("bin", "usr/bin"))
        assertTrue(TarPath.symlinkStaysInRoot("lib", "/usr/lib"))
    }

    @Test
    fun relativeSymlinks_stayingInside_areAllowed() {
        assertTrue(TarPath.symlinkStaysInRoot("etc/rc2.d/S01dbus", "../init.d/dbus"))
        assertTrue(TarPath.symlinkStaysInRoot("etc/os-release", "../usr/lib/os-release"))
        assertTrue(TarPath.symlinkStaysInRoot("etc/default/locale", "../locale.conf"))
        assertTrue(TarPath.symlinkStaysInRoot("usr/bin/vi", "vim"))
    }

    @Test
    fun relativeSymlinks_escapingRoot_areRejected() {
        // 经典 tar 逃逸：在顶层建一个往上越根的软链
        assertFalse(TarPath.symlinkStaysInRoot("evil", "../../etc/passwd"))
        assertFalse(TarPath.symlinkStaysInRoot("a", "../../../system"))
        assertFalse(TarPath.symlinkStaysInRoot("usr/bin/x", "../../../../../../data/system"))
    }

    @Test
    fun symlinkAtRootLevel_goingUp_escapes() {
        // 条目本身在根层时，一个 .. 就越界了
        assertFalse(TarPath.symlinkStaysInRoot("top", ".."))
        assertFalse(TarPath.symlinkStaysInRoot("top", "../x"))
        // 但在根层用 ./ 或子目录是合法的
        assertTrue(TarPath.symlinkStaysInRoot("top", "./usr/bin"))
        assertTrue(TarPath.symlinkStaysInRoot("top", "usr/bin"))
    }

    @Test
    fun emptyOrNullByteLinkTarget_isRejected() {
        assertFalse(TarPath.symlinkStaysInRoot("x", ""))
        assertFalse(TarPath.symlinkStaysInRoot("x", "/usr\u0000/bin"))
    }

    @Test
    fun dotDotThatStaysAtRootLevel_isFine() {
        // 在 usr/bin 里用 ../../ 回到根，还是界内
        assertTrue(TarPath.symlinkStaysInRoot("usr/bin/x", "../../bin/y"))
        // 再多一个 .. 就越界了
        assertFalse(TarPath.symlinkStaysInRoot("usr/bin/x", "../../../bin/y"))
    }
}
