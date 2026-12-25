package dev.jishu.agent.core

import java.io.File

/**
 * tar 归档条目的路径安全判定（纯 JVM，可单测）。
 *
 * 为什么单独抽出来：这段逻辑决定「解压一个不可信归档会不会写到 rootfs 外面去」，
 * 判错的后果是**以 App（或 root）身份往任意路径写文件**。而且它有两层语义容易写错：
 *
 *  1. **条目名**：绝对路径（`/etc/passwd`）必须拒绝 —— Java 的 `File(parent, "/x")`
 *     会**忽略 parent** 直接指向 `/x`。`..` 段同理。这两条与宿主路径无关，直接判字符串。
 *
 *  2. **软链目标**：这里的语义**不是**「按宿主文件系统解析」，而是「按容器内解析」。
 *     rootfs 是给 chroot/proot 用的，所以：
 *       - 绝对目标（`/proc/self/fd`、`/usr/bin/mawk`）在容器里就是**从 rootfs 根起算**，
 *         天然在界内 —— 实测真实环境包里这类软链有 1391 个（dev/fd、etc/alternatives
 *         底下那批、usr/lib 里一堆指向 /usr/share 的），一律拒绝会让每个真实包都装不上；
 *       - 相对目标（`../init.d/dbus`）从条目所在目录起算，折叠 `..` 之后一旦越过根，
 *         就是逃逸（经典 tar 逃逸手法：先建一个 `x -> ../../../system` 的软链，
 *         之后任何写进 `x/` 的普通条目都会落到 rootfs 外面）。
 *
 * 所以折叠 `..` 用**纯字符串栈**做，不碰磁盘 —— 绝不能调 `canonicalPath`：
 * 那会把软链也解析掉，结果取决于当前磁盘上已经建了哪些软链，既不可判定也不好测。
 */
object TarPath {

    /**
     * 归档条目名是否可接受（不接受绝对路径与 `..` 段，也不接受空字节）。
     *
     * @param raw tar 里的原始名字（已去掉前导 `./` 也行，不去也行）
     */
    fun isSafeEntryName(raw: String): Boolean {
        val name = raw.removePrefix("./")
        if (name.isEmpty()) return true          // 空条目名由调用方跳过，不算越界
        if (name.contains('\u0000')) return false
        if (name.startsWith("/")) return false
        if (name.startsWith("\\")) return false  // Windows 风格的绝对路径
        return name.split('/').none { it == ".." }
    }

    /**
     * 解析后（真实磁盘语义）[target] 是否仍在 [dst] 目录内。**写普通文件/目录前必须过这一关。**
     *
     * 为什么软链目标只做字符串判定不够：允许绝对软链（容器语义）之后，一个恶意包可以
     *  1) 先来一个软链条目 `x -> /usr`（字符串判定放行 —— 在 chroot 里它就是容器内 /usr）；
     *  2) 再来一个普通条目 `x/evil`；
     * 解压发生在**宿主**上，`FileOutputStream("dst/x/evil")` 会跟着软链写到宿主的 /usr/evil。
     *
     * 这一步用 `canonicalPath`（会把已存在的软链解析掉）比对，正好能抓住这种情况：
     * 解析后落在 dst 外面 → 拒绝。也顺带能挡住「目标是已存在的、指向外部的软链」。
     *
     * 边界要用 `dst + File.separator` 前缀：`/a/rootfs` 会误把 `/a/rootfs2` 判成里面。
     */
    fun resolvedInside(dst: File, target: File): Boolean {
        val d = try { dst.canonicalPath } catch (e: Exception) { dst.absolutePath }
        val t = try { target.canonicalPath } catch (e: Exception) { target.absolutePath }
        return t == d || t.startsWith(d + File.separator)
    }

    /**
     * 软链目标是否仍在 rootfs 之内（容器语义）。
     *
     * @param entryName 软链条目自己的名字（相对 rootfs 根，如 `etc/rc2.d/S01dbus`）
     * @param linkTarget tar 里记录的 linkName
     */
    fun symlinkStaysInRoot(entryName: String, linkTarget: String): Boolean {
        if (linkTarget.isEmpty() || linkTarget.contains('\u0000')) return false
        // 绝对目标：容器里从 rootfs 根起算。折叠 .. 也只会在根上打转（POSIX 里 /.. == /）
        if (linkTarget.startsWith("/")) return true
        // 相对目标：从条目所在目录起算
        val base = entryName.removePrefix("./").trimEnd('/').substringBeforeLast('/', "")
        val parts = ArrayList<String>()
        if (base.isNotEmpty()) base.split('/').filter { it.isNotEmpty() }.forEach { parts.add(it) }
        for (seg in linkTarget.split('/')) {
            when (seg) {
                "", "." -> continue
                ".." -> {
                    // 已经在根上再 .. = 逃出 rootfs，直接判死
                    if (parts.isEmpty()) return false
                    parts.removeAt(parts.size - 1)
                }
                else -> parts.add(seg)
            }
        }
        // 折叠完仍在界内（不管最后落在哪一层，只要没越过根就合法）
        return true
    }
}
