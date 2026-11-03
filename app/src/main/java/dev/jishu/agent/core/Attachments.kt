package dev.jishu.agent.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import dev.jishu.agent.core.EngineLog

/**
 * 附件导入：把用户从相册 / 文件管理器选的 URI 落到 App 私有目录。
 *
 * 为什么要复制一份：ContentResolver 给的 URI 是临时授权，进程重启或权限回收后就读不到了；
 * 会话历史里要能回放图片，必须有自己的副本。
 */
object Attachments {

    // 单文件复制上限：不限制（用户明确要求）。留一个防 long 溢出的安全阀，实际不会触发。
    private val MAX_COPY_BYTES = Long.MAX_VALUE / 4
    private const val MAX_INLINE_CHARS = 96_000            // 文本内联上限

    private val TEXT_EXT = setOf(
        "txt", "md", "markdown", "json", "jsonl", "xml", "yaml", "yml", "toml", "csv", "tsv",
        "log", "ini", "conf", "cfg", "properties", "env",
        "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "htm", "css", "scss",
        "sh", "bash", "zsh", "gradle", "pro", "sql", "rs", "go", "c", "h", "cpp", "hpp",
        "swift", "m", "mm", "rb", "php", "lua", "dart", "vue", "srt", "diff", "patch",
    )

    fun isTextName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in TEXT_EXT

    /**
     * 复制到 destDir。图片会顺带压缩成 JPEG，省得每次请求都从原图重新解码。
     * 失败返回 null（调用方负责提示）。
     */
    /** 导入结果：成功带附件，失败带文件名+具体原因（调用方据此提示，别让用户猜）。 */
    sealed class ImportResult {
        data class Ok(val att: Attachment) : ImportResult()
        data class Fail(val name: String, val reason: String) : ImportResult()
    }

    /** 兼容旧调用：只关心成没成。 */
    fun import(ctx: Context, uri: Uri, destDir: File): Attachment? =
        when (val r = importDetailed(ctx, uri, destDir)) {
            is ImportResult.Ok -> r.att
            is ImportResult.Fail -> null
        }

    /** 带失败原因的导入：URI 无权限 / 图片解码失败 / 写入异常 都能说清是哪个文件、为什么。 */
    fun importDetailed(ctx: Context, uri: Uri, destDir: File): ImportResult = try {
        destDir.mkdirs()
        val name = displayName(ctx, uri) ?: "attachment_${System.currentTimeMillis()}"
        val mime = ctx.contentResolver.getType(uri) ?: ""
        val image = mime.startsWith("image/") || name.isImageName()
        val att = if (image) importImage(ctx, uri, destDir, name) else importRaw(ctx, uri, destDir, name)
        if (att != null) ImportResult.Ok(att)
        else {
            // 失败必须留痕：图片导入失败以前是静默的，用户只说"不显示"，
            // 排查时没有任何线索。现在 name/mime/是否图片都落 engine.log。
            EngineLog.log("Attach", "导入失败 name=$name mime=$mime image=$image")
            ImportResult.Fail(
                name,
                if (image) "图片解码失败（格式不支持或图片过大）" else "文件读取失败（URI 无权限或已失效）",
            )
        }
    } catch (e: Throwable) {
        ImportResult.Fail("未知文件", "导入异常：${e.javaClass.simpleName ?: "未知错误"}")
    }

    private fun String.isImageName(): Boolean =
        substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")

    private fun importImage(ctx: Context, uri: Uri, destDir: File, name: String): Attachment? = runCatching {
        // 先只读尺寸算采样率，避免大图直接解码 OOM
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // 先只读尺寸算采样率，避免大图直接解码 OOM。
        // 注意：bounds 模式下 decodeStream 恒返回 null，不能拿它的返回值判流是否打开——
        // 早先写成 `openInputStream(uri)?.use { decodeStream(...) } ?: return null`，
        // use 的返回值就是 decodeStream 的 null，导致所有图片都被误判成导入失败。
        val inp = ctx.contentResolver.openInputStream(uri) ?: return null
        inp.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // 长边 1600 存盘，够清晰又不至于占空间；请求时再降到 1280
        val maxSide = 1600
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = ctx.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, opts)
        } ?: return null
        val scale = maxOf(src.width, src.height).toFloat() / maxSide
        val bmp: Bitmap = if (scale > 1f) {
            Bitmap.createScaledBitmap(
                src,
                (src.width / scale).toInt().coerceAtLeast(1),
                (src.height / scale).toInt().coerceAtLeast(1),
                true,
            ).also { if (it !== src) src.recycle() }
        } else src

        val out = File(destDir, "${System.currentTimeMillis()}_${safeBase(name)}.jpg")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
        Attachment(out.absolutePath, name, isImage = true, size = out.length())
    }.getOrNull()

    private fun importRaw(ctx: Context, uri: Uri, destDir: File, name: String): Attachment? {
        val out = File(destDir, "${System.currentTimeMillis()}_${safeBase(name)}")
        var copied = 0L
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(out).use { fos ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    copied += n
                    fos.write(buf, 0, n)
                }
            }
        } ?: return null
        if (!out.isFile) return null
        return Attachment(out.absolutePath, name, isImage = false, size = out.length())
    }

    /**
     * 文本类附件的内容内联进提示词；二进制返回 null，让模型自己去 read / sh 看。
     */
    fun inlineText(a: Attachment): String? {
        if (a.isImage || !isTextName(a.name)) return null
        val f = File(a.path)
        if (!f.isFile) return null
        if (f.length() > MAX_INLINE_CHARS) {
            // 太大的文本只截前 96KB，剩下的告诉模型自己读
            val head = f.readText().take(MAX_INLINE_CHARS)
            return head + "\n…（已截断，完整内容见 ${a.path}，可用 read 工具分段查看）"
        }
        val text = runCatching { f.readText() }.getOrNull() ?: return null
        if (text.contains('\u0000')) return null
        return text
    }

    private fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) c.getString(i) else null
            } else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    private fun safeBase(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        return if (cleaned.length > 60) cleaned.take(60) else cleaned.ifBlank { "file" }
    }
}
