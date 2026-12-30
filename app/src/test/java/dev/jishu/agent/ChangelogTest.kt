package dev.jishu.agent

import dev.jishu.agent.core.Changelog
import dev.jishu.agent.core.AppMeta
import org.junit.Assert.*
import org.junit.Test

/** 更新公告数据与「该不该弹」判定单测。 */
class ChangelogTest {

    @Test
    fun meta_pointsToAuthorRepo() {
        assertEquals("mycolor401", AppMeta.AUTHOR)
        assertEquals("https://github.com/mycolor401", AppMeta.AUTHOR_URL)
        assertEquals("https://github.com/mycolor401/JiShu", AppMeta.REPO_URL)
        assertTrue(AppMeta.RELEASES_URL.endsWith("/releases/latest"))
    }

    @Test
    fun latest_isFirstAndNonEmpty() {
        val n = Changelog.latest()
        assertEquals("1.3.0", n.version)
        assertTrue(n.headline.isNotBlank())
        assertTrue(n.groups.isNotEmpty())
        assertTrue(n.groups.all { it.name.isNotBlank() && it.items.isNotEmpty() })
    }

    @Test
    fun forVersion_toleratesVPrefix() {
        assertEquals("1.3.0", Changelog.forVersion("1.3.0")?.version)
        assertEquals("1.2.8", Changelog.forVersion("1.2.8")?.version)
        assertEquals("1.2.8", Changelog.forVersion("v1.2.8")?.version)
        assertEquals("1.2.8", Changelog.forVersion("V1.2.8")?.version)
        assertNull(Changelog.forVersion("9.9.9"))
        assertNull(Changelog.forVersion(""))
    }

    @Test
    fun shouldAnnounce_firstInstall() {
        // 全新安装：lastSeen 为空，当前版本有公告 → 弹
        assertTrue(Changelog.shouldAnnounce("1.3.0", ""))
    }

    @Test
    fun shouldAnnounce_sameVersion_neverRepeats() {
        // 看过一次之后，同版本重启不再弹
        assertFalse(Changelog.shouldAnnounce("1.2.8", "1.2.8"))
        assertFalse(Changelog.shouldAnnounce("v1.2.8", "1.2.8"))
    }

    @Test
    fun shouldAnnounce_upgradeFromOldVersion() {
        assertTrue(Changelog.shouldAnnounce("1.2.8", "1.2.7"))
    }

    @Test
    fun shouldAnnounce_unknownVersion_doesNotPopBlankDialog() {
        // 新版本还没写公告 → 不弹，而不是弹一个空框
        assertFalse(Changelog.shouldAnnounce("9.9.9", "1.3.0"))
        assertFalse(Changelog.shouldAnnounce("", "1.2.8"))
    }

    @Test
    fun versionList_sortedNewestFirst() {
        val vs = Changelog.releases.map { it.version }
        assertEquals(vs.sortedDescending(), vs)
    }

    // ---------------- 自动公告（构建期生成，按 versionCode 判定） ----------------

    @Test
    fun parseAuto_readsCodeDateItems() {
        val raw = "code=1398\ndate=2026-12-15\n- 修了长按复制\n- 文件页卡片压扁\n"
        val a = Changelog.parseAuto(raw)
        assertNotNull(a)
        assertEquals(1398, a!!.code)
        assertEquals("2026-12-15", a.date)
        assertEquals(listOf("修了长按复制", "文件页卡片压扁"), a.items)
    }

    @Test
    fun parseAuto_withoutItems_isNull() {
        // 只有 code 没有条目 → 等于没有公告，不弹空框
        assertNull(Changelog.parseAuto("code=1398\ndate=2026-12-15\n"))
        assertNull(Changelog.parseAuto("date=2026-12-15\n- x\n"))
        assertNull(Changelog.parseAuto(""))
    }

    @Test
    fun toReleaseNote_carriesVersionAndCode() {
        val a = Changelog.AutoRelease(1398, "2026-12-15", listOf("改动 A"))
        val note = a.toReleaseNote("1.2.8")
        assertEquals("1.2.8(1398)", note.version)
        assertEquals(1, note.groups.size)
        assertEquals(listOf("改动 A"), note.groups[0].items)
    }

    @Test
    fun shouldAnnounceCode_onlyWhenNewerCode() {
        // 新包（code 变大）才弹
        assertTrue(Changelog.shouldAnnounceCode(1398, 1397))
        // 同包不重复弹
        assertFalse(Changelog.shouldAnnounceCode(1398, 1398))
        // 旧包（降级安装）不弹
        assertFalse(Changelog.shouldAnnounceCode(1397, 1398))
        // 首次安装（lastSeen=0）弹
        assertTrue(Changelog.shouldAnnounceCode(1398, 0))
        // code 拿不到时不弹
        assertFalse(Changelog.shouldAnnounceCode(0, 0))
    }
}
