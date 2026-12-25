package dev.jishu.agent

import dev.jishu.agent.core.dashscopeBase
import dev.jishu.agent.core.isHappyWanModel
import dev.jishu.agent.core.isQwenImageModel
import dev.jishu.agent.core.isWan3VideoModel
import dev.jishu.agent.core.videoResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 百炼端点选择的回归测试。
 *
 * 这几个判断全是「判错就 401/400、编译期发现不了」的类型：
 * Token Plan 的 sk-sp- key 打公共域名一定 401 InvalidApiKey，
 * 而官方文档把「误用百炼通用 Base URL」列为 401 最常见原因。
 * 所以把规则钉死在单测里，改代码时先跑它。
 */
class MediaBaseTest {

    @Test
    fun tokenPlanKeyGoesToTokenPlanEndpoint() {
        // 只用假前缀做判定，严禁把真 key 写进测试——本仓库有公开镜像。
        val k = "sk-sp-0000000000000000000000000000"
        assertEquals(
            "https://token-plan.cn-beijing.maas.aliyuncs.com",
            dashscopeBase("", k),
        )
    }

    @Test
    fun payAsYouGoKeyGoesToPublicEndpoint() {
        assertEquals(
            "https://dashscope.aliyuncs.com",
            dashscopeBase("", "sk-1234567890abcdef"),
        )
    }

    @Test
    fun explicitBaseUrlWins() {
        val ws = "https://ws-abc123.cn-beijing.maas.aliyuncs.com"
        // 用户显式填的域名优先级最高，key 前缀不该覆盖它
        assertEquals(ws, dashscopeBase(ws, "sk-sp-xxxx"))
        assertEquals(ws, dashscopeBase(ws, "sk-xxxx"))
        // 尾部斜杠要被吃掉，否则拼出 //api/v1
        assertEquals(ws, dashscopeBase("$ws/", "sk-xxxx"))
    }

    @Test
    fun blankEnoughFallsBackToPublic() {
        assertEquals("https://dashscope.aliyuncs.com", dashscopeBase("", ""))
        assertEquals("https://dashscope.aliyuncs.com", dashscopeBase("   ", ""))
    }

    @Test
    fun modelFamiliesAreRecognisedCaseInsensitively() {
        assertTrue(isWan3VideoModel("wan3.0-video"))
        assertTrue(isWan3VideoModel("WAN3.0-video-prime"))
        assertFalse(isWan3VideoModel("wan2.5-t2v-preview"))

        assertTrue(isHappyWanModel("happywan"))
        assertTrue(isHappyWanModel("happywan-prime-us"))
        assertFalse(isHappyWanModel("happyhorse-1.1-t2v"))
        assertFalse(isHappyWanModel("wan3.0-video"))

        assertTrue(isQwenImageModel("qwen-image-3.0-pro"))
        assertFalse(isQwenImageModel("wanx2.1-t2i-turbo"))
    }

    @Test
    fun resolutionConvergesToOfficialTiers() {
        // wan3 / happywan 只认三档，传具体像素会 400
        assertEquals("480P", videoResolution("854x480"))
        assertEquals("720P", videoResolution("1280x720"))
        assertEquals("1080P", videoResolution("1920x1080"))
        assertEquals("1080P", videoResolution(null))
        assertEquals("1080P", videoResolution("2048x2048"))
    }
}