package dev.jishu.agent.core

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 配置快照：每天把 jishu.xml 留一份副本，保留最近若干份。
 *
 * 为什么需要它：实测踩过一次「配置被清空」——`jishu.xml` 的 SELinux 标签被外部进程改成
 * `unlabeled`，SharedPreferences 每次保存都在 rename 那一步失败且静默吞掉，于是设置改完
 * 重启就还原，持续十二小时无人察觉。事后想找回原值，能用的只有十天前外人留下的 `.bak`，
 * 里面的 `profiles` 早已过期，整份还原会把当前模型配置冲掉。
 *
 * 机枢原先只备份**会话和模型档案**（BackupManager），不含 MCP 服务器、主题、环境选择、
 * 思考等级这些同样存在 jishu.xml 里的东西。这类「某次写入丢键」的事故因此毫无自愈能力。
 *
 * 设计约束：
 *  - 每天最多一份，覆盖当天（防止每次启动都写）；
 *  - 只保留最近 [KEEP] 份，从旧到新删；总量几十 KB，不心疼；
 *  - 全部 IO 用 runCatching 包住：快照失败绝不能反噬启动流程；
 *  - 只读不改源文件，纯拷贝。
 */
object ConfigSnapshot {

    /** 保留几份历史快照。按天算，7 份 = 最近一周。 */
    const val KEEP = 7

    private const val DIR = "config_snapshots"

    private fun dirOf(ctx: Context): File = File(ctx.filesDir, DIR)

    private fun stampOf(now: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

    /**
     * 生成/更新今天的快照，并清理超期副本。
     *
     * @return 快照目录下当前的文件数；失败返回 -1（调用方一般不关心，刻意不抛）
     */
    fun rotate(ctx: Context, now: Long = System.currentTimeMillis()): Int = runCatching {
        val src = File(ctx.applicationInfo.dataDir, "shared_prefs/jishu.xml")
        // 源文件不存在（首装还没写过配置）→ 没什么可备份的，直接返回
        if (!src.isFile) return 0

        val dir = dirOf(ctx)
        if (!dir.isDirectory && !dir.mkdirs()) return -1

        val today = File(dir, "jishu-${stampOf(now)}.xml")
        // 今天已经有了就不再重写：一整天里反复启动只需第一份，
        // 也避免把「当天早些时候的好配置」用后来被破坏的内容覆盖掉
        if (!today.isFile) {
            // 先写 .tmp 再改名：中途被杀不会留下半个 XML 被误当成有效快照
            val tmp = File(dir, "${today.name}.tmp")
            src.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(today)) {
                tmp.delete()
                return -1
            }
        }

        // 清理超期：按文件名日期排序（格式 yyyy-MM-dd 字典序即时间序）
        val all = dir.listFiles { f -> f.isFile && f.name.startsWith("jishu-") && f.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (all.size > KEEP) {
            all.dropLast(KEEP).forEach { runCatching { it.delete() } }
        }
        dir.listFiles()?.count { it.isFile && it.name.endsWith(".xml") } ?: 0
    }.getOrDefault(-1)

    /** 列出已有快照（新→旧），供将来的「从快照恢复」入口用。 */
    fun list(ctx: Context): List<File> =
        dirOf(ctx).listFiles { f -> f.isFile && f.name.startsWith("jishu-") && f.name.endsWith(".xml") }
            ?.sortedByDescending { it.name }
            .orEmpty()
}
