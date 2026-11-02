package dev.jishu.agent.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 图片 → data URL。
 *
 * 为什么要在本地压：手机相册里随手一张就是 3–5MB，直接 base64 进请求体
 * 会把上下文和流量一起吃满，多数 OpenAI 兼容端点对请求体也有硬上限。
 * 统一缩到长边 1280、JPEG 85，一张大约 80–200KB，清晰度对模型识别足够。
 */
object Images {

    private const val MAX_SIDE = 1280
    private const val QUALITY = 85

    /** 简单 LRU：同一条会话里重复请求会反复编码同一张图 */
    private val cache = object : LinkedHashMap<String, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 8
    }

    fun toDataUrl(path: String): String? = synchronized(cache) {
        cache[path]?.let { return it }
        val url = runCatching { encode(path) }.getOrNull() ?: return null
        cache[path] = url
        url
    }

    private fun encode(path: String): String? {
        val f = File(path)
        if (!f.isFile || f.length() == 0L) return null

        // 先读尺寸，按需降采样，避免整张大图进内存
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE * 2 || bounds.outHeight / sample > MAX_SIDE * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = BitmapFactory.decodeFile(path, opts) ?: return null

        val scale = maxOf(src.width, src.height).toFloat() / MAX_SIDE
        val bmp: Bitmap = if (scale > 1f) {
            val w = (src.width / scale).toInt().coerceAtLeast(1)
            val h = (src.height / scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(src, w, h, true).also { if (it !== src) src.recycle() }
        } else src

        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, bos)
        bmp.recycle()

        val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }

    /**
     * 缩略图缓存。
     *
     * 之前 thumbnail 每次调用都完整解码两遍（先读尺寸、再出图）外加一次缩放，
     * 而调用点是 remember(path) { Images.thumbnail(path, 320) }：
     * 返回会话时 ChatScreen 整个重建、remember 全部失效，于是会话里每张可见图片
     * 都重新解码一遍——返回会话时的白屏主要就是这里来的。加缓存后同一张图只解码一次。
     *
     * key 带 targetPx：同一张图会按 160 / 320 两种尺寸被请求，分开存，避免拿错尺寸。
     * 上限 8MB：320px 的缩略图一张约 400KB，能放十几张，超出后自动淘汰最久未用的。
     */
    private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024) {
        // size 单位自定，这里统一按 KB 计，与构造参数的 24 * 1024 对应。
    // 24MB：查看器全图(1280 长边约 6.5MB)和消息缩略图混存，切页不用反复解码。
        // maxOf(1, ...) 防止小于 1KB 的小图算出 size 0 被立刻淘汰。
        override fun sizeOf(key: String, value: Bitmap): Int = maxOf(1, value.byteCount / 1024)
    }

    /** 桌面缩略图用：直接解码到指定宽度，命中缓存则不再解码 */
    fun thumbnail(path: String, targetPx: Int = 160): Bitmap? {
        val key = "$path@$targetPx"
        // isRecycled 兜底：万一这张位图在别处被回收过，就当没命中，重新解码一份
        thumbCache.get(key)?.let { if (!it.isRecycled) return it }
        val bmp = decodeThumbnail(path, targetPx) ?: return null
        thumbCache.put(key, bmp)
        return bmp
    }

    /** 真正的解码逻辑。抽出来只为让 thumbnail 保持「查缓存 → 解码 → 存缓存」三步清晰。 */
    private fun decodeThumbnail(path: String, targetPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > targetPx * 2) sample *= 2
        val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = maxOf(bmp.width, bmp.height).toFloat() / targetPx
        if (scale <= 1f) bmp
        else Bitmap.createScaledBitmap(bmp, (bmp.width / scale).toInt(), (bmp.height / scale).toInt(), true)
            .also { if (it !== bmp) bmp.recycle() }
    }.getOrNull()
}
