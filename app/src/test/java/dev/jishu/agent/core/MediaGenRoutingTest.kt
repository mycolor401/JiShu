package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 百炼生图模型分流规则的回归测试。
 *
 * qwen-image 系列和 wanx 系列走两个完全不同的端点，判错会 400 "url error"，
 * 而且这是运行时才知道的错误、编译期查不出来。实测踩过：
 * 拿 qwen-image-3.0-pro 打老的 text2image/image-synthesis 就报
 * `url error, please check url!`。这组测试把规则钉死。
 */
class MediaGenRoutingTest {

    @Test
    fun `qwen-image 系列识别为新一代端点`() {
        assertTrue(isQwenImageModel("qwen-image-3.0-pro"))
        assertTrue(isQwenImageModel("qwen-image-2.1-turbo"))
        assertTrue(isQwenImageModel("qwen-image-2.0-pro"))
    }

    @Test
    fun `大小写与空白不影响识别`() {
        // 用户手填模型名时带空格或大小写混乱是常事，不该因此走错端点
        assertTrue(isQwenImageModel("  Qwen-Image-3.0-Pro  "))
        assertTrue(isQwenImageModel("QWEN-IMAGE-3.0-pro"))
    }

    @Test
    fun `wanx 系列仍走老端点`() {
        // 这些是百炼默认的万相模型，走老的 text2image/image-synthesis 异步接口
        assertFalse(isQwenImageModel("wanx2.1-t2i-turbo"))
        assertFalse(isQwenImageModel("wan2.7-image-pro"))
        assertFalse(isQwenImageModel("wan2.5-t2v-preview"))
    }

    @Test
    fun `其它 provider 的模型名不误判`() {
        // 智谱 cogview / 方舟 doubao-seedream / 自定义 gpt-image 都不该命中百炼新端点
        assertFalse(isQwenImageModel("cogview-3-flash"))
        assertFalse(isQwenImageModel("doubao-seedream-3-0-t2i-250415"))
        assertFalse(isQwenImageModel("gpt-image-1"))
    }

    @Test
    fun `空串与相似前缀不误判`() {
        assertFalse(isQwenImageModel(""))
        assertFalse(isQwenImageModel("  "))
        // 必须是 qwen-image 前缀，单纯的 qwen / qwen-plus 是对话模型，不该命中
        assertFalse(isQwenImageModel("qwen3.8-flash"))
        assertFalse(isQwenImageModel("qwen-plus"))
    }

    @Test
    fun `wan3-video 系列识别为新一代参数体系`() {
        assertTrue(isWan3VideoModel("wan3.0-video"))
        assertTrue(isWan3VideoModel("wan3.0-video-prime"))
        assertTrue(isWan3VideoModel("  WAN3.0-VIDEO  "))
    }

    @Test
    fun `老视频模型不误判为 wan3`() {
        // 老 wan2.x 走 size + duration 参数，首帧图走 img_url，不能混用 wan3 的 media 格式
        assertFalse(isWan3VideoModel("wan2.5-t2v-preview"))
        assertFalse(isWan3VideoModel("wan2.7-i2v"))
        assertFalse(isWan3VideoModel("wan2.2-kf2v-flash"))
        assertFalse(isWan3VideoModel("cogvideox-flash"))
    }

    @Test
    fun `分辨率映射到 wan3 的三档`() {
        // wan3 只认 1080P / 720P / 480P，不接受具体像素，必须收敛
        assertEquals("480P", videoResolution("480x854"))
        assertEquals("720P", videoResolution("720*1280"))
        assertEquals("1080P", videoResolution("1920x1080"))
        assertEquals("1080P", videoResolution(""))       // 留空走官方默认档
        assertEquals("1080P", videoResolution(null))
        // 1280x720 高度是 720，正确映射 720P（我上一版把期望写成 1080P 是错的）
        assertEquals("720P", videoResolution("1280x720"))
        // 1440p 不在 wan3 的三档里，保守收敛到 1080P
        assertEquals("1080P", videoResolution("2560x1440"))
    }
}
