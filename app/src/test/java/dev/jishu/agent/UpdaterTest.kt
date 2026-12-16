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

    @Test
    fun humanSize_usesReadableUnits() {
        assertEquals("10.0 MB", Updater.humanSize(10 * 1024 * 1024))
        assertEquals("512 KB", Updater.humanSize(512 * 1024))
        assertEquals("100 B", Updater.humanSize(100))
    }
}
