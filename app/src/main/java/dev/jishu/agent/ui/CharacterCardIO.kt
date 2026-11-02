package dev.jishu.agent.ui

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * 角色卡导入导出：SillyTavern 标准 PNG 卡（tEXt "chara" 块存 base64 JSON）+ 纯 JSON。
 * 与 Eta / 太墟 / SillyTavern 角色卡互通。
 */
object CharacterCardIO {

    /** 从 PNG 字节里读 tEXt keyword=chara 的 base64，解出角色卡 */
    fun readPngCard(bytes: ByteArray): CharacterCard? {
        val b64 = readPngTextChunk(bytes, "chara") ?: return null
        val json = runCatching { String(Base64.decode(b64, Base64.DEFAULT)) }.getOrNull() ?: return null
        return CharacterCard.fromJson(json)
    }

    /** 把角色卡写成 PNG（纯色底图 + tEXt chara 块），返回 PNG 字节 */
    fun writePngCard(
        card: CharacterCard,
        w: Int = 400,
        h: Int = 400,
        argb: Int = 0xFF6C5CE7.toInt(),
    ): ByteArray? {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(argb)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        val png = baos.toByteArray()
        val json = card.toJson()
        val b64 = Base64.encodeToString(json.toByteArray(), Base64.NO_WRAP)
        return insertPngTextChunk(png, "chara", b64)
    }

    /* ---------- PNG chunk 操作 ---------- */

    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun readPngTextChunk(png: ByteArray, keyword: String): String? {
        if (png.size < 8 || !png.copyOfRange(0, 8).contentEquals(PNG_SIG)) return null
        var off = 8
        while (off + 8 <= png.size) {
            val len = be32(png, off)
            if (len < 0) return null
            val type = String(png, off + 4, 4, Charsets.ISO_8859_1)
            val dataStart = off + 8
            if (dataStart + len + 4L > png.size) return null
            if (type == "tEXt") {
                val data = png.copyOfRange(dataStart, dataStart + len)
                val z = data.indexOf(0)
                if (z > 0) {
                    val kw = String(data, 0, z, Charsets.ISO_8859_1)
                    if (kw == keyword) return String(data, z + 1, data.size - z - 1, Charsets.ISO_8859_1)
                }
            }
            off = dataStart + len + 4
            if (type == "IEND") break
        }
        return null
    }

    private fun insertPngTextChunk(png: ByteArray, keyword: String, text: String): ByteArray? {
        if (png.size < 8 || !png.copyOfRange(0, 8).contentEquals(PNG_SIG)) return null
        val iend = findChunk(png, "IEND") ?: return null
        val kw = keyword.toByteArray(Charsets.ISO_8859_1)
        val tx = text.toByteArray(Charsets.ISO_8859_1)
        val data = kw + byteArrayOf(0) + tx
        val chunk = ByteArray(4 + 4 + data.size + 4)
        be32(chunk, 0, data.size)
        System.arraycopy("tEXt".toByteArray(), 0, chunk, 4, 4)
        System.arraycopy(data, 0, chunk, 8, data.size)
        val crc = CRC32().apply {
            update("tEXt".toByteArray()); update(data)
        }.value.toInt()
        be32(chunk, 8 + data.size, crc)
        val out = ByteArray(png.size + chunk.size)
        System.arraycopy(png, 0, out, 0, iend)
        System.arraycopy(chunk, 0, out, iend, chunk.size)
        System.arraycopy(png, iend, out, iend + chunk.size, png.size - iend)
        return out
    }

    private fun findChunk(png: ByteArray, type: String): Int? {
        var off = 8
        while (off + 8 <= png.size) {
            val len = be32(png, off)
            if (len < 0) return null
            val t = String(png, off + 4, 4, Charsets.ISO_8859_1)
            if (t == type) return off
            off = off + 8 + len + 4
        }
        return null
    }

    private fun be32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private fun be32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v ushr 24).toByte(); b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte(); b[off + 3] = v.toByte()
    }
}
