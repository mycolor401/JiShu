package dev.jishu.agent

import dev.jishu.agent.core.Updater
import org.junit.Assert.*
import org.junit.Test

/** 在线更新的纯逻辑单测：构建号解析、镜像候选、公告解析。 */
class UpdaterTest {

    @Test
    fun parseCode_readsTrailingBuildNumber() {
        assertEquals(1398, Updater.parseCode("v1.2.8-1398"))
        assertEquals(1398, Updater.parseCode("机枢 v1.2.8 (1398)"))
        assertEquals(1398, Updater.parseCode("JiShu-v1.2.8.1398.apk"))
        // 没有构建号就返回 0，调用方据此判「不是可比较的发布」
        assertEquals(0, Updater.parseCode("v1.2.8"))
        assertEquals(0, Updater.parseCode(""))
    }

    @Test
    fun isNewer_onlyWhenRemoteCodeGreater() {
        val rel = dev.jishu.agent.core.RemoteRelease(
            tag = "v1.2.8-1399", code = 1399, title = "x", apk = null,
            notes = emptyList(), pageUrl = "u",
        )
        assertTrue(Updater.isNewer(rel, 1398))
        assertFalse(Updater.isNewer(rel, 1399))
        assertFalse(Updater.isNewer(rel, 1400))
        // 本地 code 拿不到时不提示升级，避免每次都弹
        assertFalse(Updater.isNewer(rel, 0))
        // 远端解析不出 code 时同样不提示
        assertFalse(Updater.isNewer(rel.copy(code = 0), 1398))
    }

    @Test
    fun candidates_mirrorFirstAndOriginalLast() {
        val url = "https://github.com/mycolor401/JiShu/releases/download/v1/JiShu.apk"
        val c = Updater.candidates(url)
        assertEquals(2, c.size)
        assertTrue(c[0].startsWith(Updater.MIRROR))
        assertEquals(url, c[1])

        // 非 GitHub 地址不插代理前缀
        val other = "https://example.com/a.apk"
        assertEquals(listOf(other), Updater.candidates(other))
    }

    @Test
    fun parseNotes_keepsChangeGroupsAndSkipsMeta() {
        val body = """
            ## 安装包

            | 文件 | versionCode |
            |---|---|
            | `JiShu.apk` | 1399 |

            ## 交互与视觉

            - 任务管理卡片压扁，留白收掉
            - 思考块高度收窄
            - 对话间距整体收紧

            ## 新手感

            - 在线更新按钮放到关于页
        """.trimIndent()
        val gs = Updater.parseNotes(body)
        // 「安装包」这一节是元信息，不进行为条目
        assertTrue(gs.none { it.name.contains("安装") })
        assertEquals(listOf("交互与视觉", "新手感"), gs.map { it.name })
        assertEquals(3, gs[0].items.size)
        assertTrue(gs[0].items[0].contains("任务管理卡片"))
        // 表格行不能混进条目
        assertTrue(gs.flatMap { it.items }.none { it.startsWith("|") })
    }

    @Test
    fun parseNotes_emptyBody_returnsEmpty() {
        assertTrue(Updater.parseNotes("").isEmpty())
        assertTrue(Updater.parseNotes("随便一段没有小节的文字").isEmpty())
    }

    /**
     * 「点了在线更新啥都没发生」的回归测试。
     *
     * 旧逻辑把拉到的发布信息**永久**缓存，命中缓存直接 return、连请求都不发：
     * 装完 1406 点过一次之后，缓存就钉死「最新 = 1406」，1407 发出来再点按钮
     * 只会得到「已是最新版本」——而且那句文案上次就写过、值没变、界面不重组，
     * 屏幕上连一个字都不动。这里把「该不该重新拉」的判据钉死。
     */
    @Test
    fun shouldRefetch_neverSticksToStaleCache() {
        // 没有缓存 → 必须查
        assertTrue(Updater.shouldRefetch(hasCache = false, cacheAgeMs = -1))
        // 用户手动点（force）→ 不管缓存多新都重查（这就是修掉的那个 bug）
        assertTrue(Updater.shouldRefetch(hasCache = true, cacheAgeMs = 1_000, force = true))
        // 缓存已过期 → 重查
        assertTrue(Updater.shouldRefetch(hasCache = true, cacheAgeMs = Updater.RELEASE_CACHE_TTL_MS))
        // 时间戳缺失/时钟回拨（负值）→ 当作过期，不能被 forever-cache 挡住
        assertTrue(Updater.shouldRefetch(hasCache = true, cacheAgeMs = -5))
        // 唯一允许不查的情况：有缓存、没过期、又不是手动触发（后台自动轮询省流量）
        assertFalse(Updater.shouldRefetch(hasCache = true, cacheAgeMs = 5_000))
    }

    @Test
    fun shouldAutoCheck_throttlesToFiveMinutes() {
        // 常量本身钉死：改回 6 小时那种长节流会让新版发布后半天不弹（真机实证）
        org.junit.Assert.assertEquals(5L * 60 * 1000, Updater.AUTO_CHECK_INTERVAL_MS)
        val now = 1_000_000_000_000L
        // 开关关掉永不查，哪怕从没查过
        assertFalse(Updater.shouldAutoCheck(enabled = false, lastCheckAtMs = 0, nowMs = now))
        // 从没自动查过 → 查
        assertTrue(Updater.shouldAutoCheck(enabled = true, lastCheckAtMs = 0, nowMs = now))
        // 距上次不足 5 分钟 → 不查（零常驻、零重复请求）
        assertFalse(
            Updater.shouldAutoCheck(
                enabled = true,
                lastCheckAtMs = now - Updater.AUTO_CHECK_INTERVAL_MS + 1,
                nowMs = now,
            )
        )
        // 满 5 分钟 → 查
        assertTrue(
            Updater.shouldAutoCheck(
                enabled = true,
                lastCheckAtMs = now - Updater.AUTO_CHECK_INTERVAL_MS,
                nowMs = now,
            )
        )
        // 时钟回拨 → 按到期处理（查完时间戳写成当前时刻，不会连环触发）
        assertTrue(Updater.shouldAutoCheck(enabled = true, lastCheckAtMs = now + 60_000, nowMs = now))
    }

    @Test
    fun shouldPromptUpdate_respectsDismissedVersion() {
        // 有新版、没忽略过 → 弹
        assertTrue(Updater.shouldPromptUpdate(remoteCode = 1483, localCode = 1482, dismissedCode = 0, hasApk = true))
        // 同一版本点过「稍后」→ 不再弹
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 1483, localCode = 1482, dismissedCode = 1483, hasApk = true))
        // 下一版发出来 → 照常提醒
        assertTrue(Updater.shouldPromptUpdate(remoteCode = 1484, localCode = 1482, dismissedCode = 1483, hasApk = true))
        // 没有安装包 / 不是新版 / 构建号解析不出 → 不弹
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 1483, localCode = 1482, dismissedCode = 0, hasApk = false))
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 1482, localCode = 1482, dismissedCode = 0, hasApk = true))
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 0, localCode = 1482, dismissedCode = 0, hasApk = true))
        // 严格口径：只有确认远端构建号 > 本机才弹，没新版绝不弹窗。
        // 远端同版（上面已覆盖）/ 远端更旧 / 本机构建号拿不到 / 忽略的版本比远端还新 → 一律不弹。
        // 网络失败与解析失败不走这里：fetchLatest 抛异常进 onFailure，弹窗状态根本不会被置位；
        // 解析不出构建号的发布 code=0，上面已覆盖。
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 1481, localCode = 1482, dismissedCode = 0, hasApk = true))
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 1483, localCode = 0, dismissedCode = 0, hasApk = true))
        assertFalse(Updater.shouldPromptUpdate(remoteCode = 1483, localCode = 1482, dismissedCode = 1484, hasApk = true))
    }

    @Test
    fun humanSize_usesReadableUnits() {
        assertEquals("10.0 MB", Updater.humanSize(10 * 1024 * 1024))
        assertEquals("512 KB", Updater.humanSize(512 * 1024))
        assertEquals("100 B", Updater.humanSize(100))
    }
}
