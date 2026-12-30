package dev.jishu.agent.ui.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import dev.jishu.agent.core.OfflineText
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream

/**
 * 内置离线语音识别（Vosk 中文小模型）。
 *
 * 模型资产随 APK 放在 assets/vosk-model-cn（约 72MB）；
 * Vosk 原生库只能读真实文件路径，所以首次使用时把资产解压到 filesDir/vosk/model-cn，
 * 写 .ready 版本标记，之后直接复用不再复制。解压全程在 IO 线程，串行执行。
 */
object OfflineModel {
    const val ASSET_DIR = "vosk-model-cn"
    private const val VERSION = "vosk-model-small-cn-0.22-1"
    private const val MIN_FREE_BYTES = 90L * 1024 * 1024

    private val KEY_FILES = listOf(
        "am/final.mdl",
        "conf/model.conf",
        "graph/Gr.fst",
        "graph/HCLr.fst",
        "ivector/final.ie",
    )

    /** 安装包内置了模型资产。 */
    fun isBundled(ctx: Context): Boolean = runCatching {
        val names = ctx.assets.list(ASSET_DIR)
        !names.isNullOrEmpty()
    }.getOrDefault(false)

    private fun modelDir(ctx: Context): File = File(File(ctx.filesDir, "vosk"), "model-cn")

    /** 已解压到本机且版本一致、关键文件非空。 */
    fun isReady(ctx: Context): Boolean {
        val dir = modelDir(ctx)
        val marker = File(dir, ".ready")
        if (!marker.isFile) return false
        if (runCatching { marker.readText() }.getOrDefault("") != VERSION) return false
        return KEY_FILES.all { File(dir, it).let { f -> f.isFile && f.length() > 0L } }
    }

    /**
     * 确保模型在 filesDir 可用：首次/版本变化时从 assets 递归复制到临时目录，
     * 校验关键文件后再替换正式目录。阻塞 IO，调用方放到 Dispatchers.IO。
     */
    @Synchronized
    fun ensureModel(ctx: Context): File {
        val dir = modelDir(ctx)
        if (isReady(ctx)) return dir
        val root = File(ctx.filesDir, "vosk").apply { mkdirs() }
        if (!root.isDirectory) throw IllegalStateException("无法创建语音模型目录")
        if (root.usableSpace in 0 until MIN_FREE_BYTES) {
            throw IllegalStateException("存储空间不足，无法准备离线语音模型（需要约 90MB 可用空间）")
        }
        // 旧的半成品/旧版本目录先清掉，避免临时目录 + 旧目录同时占空间
        if (dir.exists()) runCatching { dir.deleteRecursively() }
        val tmp = File(root, "model-cn.tmp")
        if (tmp.exists()) tmp.deleteRecursively()
        if (!tmp.mkdirs()) throw IllegalStateException("无法创建临时目录")
        try {
            copyAssetDir(ctx, ASSET_DIR, tmp)
            val missing = KEY_FILES.firstOrNull { File(tmp, it).let { f -> !f.isFile || f.length() <= 0L } }
            if (missing != null) throw IllegalStateException("内置语音模型不完整（缺少 " + missing + "），请重新安装应用")
            File(tmp, ".ready").writeText(VERSION)
            if (!tmp.renameTo(dir)) throw IllegalStateException("无法保存语音模型目录")
            return dir
        } catch (e: Throwable) {
            runCatching { tmp.deleteRecursively() }
            if (e is IllegalStateException) throw e
            throw IllegalStateException("准备离线语音模型失败：" + (e.message ?: e.javaClass.simpleName))
        }
    }

    private fun copyAssetDir(ctx: Context, path: String, dst: File) {
        val am = ctx.assets
        val children = am.list(path).orEmpty()
        if (children.isEmpty()) {
            dst.parentFile?.mkdirs()
            am.open(path).use { input ->
                FileOutputStream(dst).use { out -> input.copyTo(out, 64 * 1024) }
            }
            return
        }
        if (!dst.exists() && !dst.mkdirs()) throw IllegalStateException("无法创建目录 " + dst.name)
        for (name in children) {
            copyAssetDir(ctx, path + "/" + name, File(dst, name))
        }
    }
}

/**
 * 一次离线识别会话：持有 Vosk Model/Recognizer 与 AudioRecord。
 * 必须在 IO 线程 run，结束后 close；open 失败会自行释放已建资源。
 */
class OfflineSession private constructor(
    private val model: Model,
    private val recognizer: Recognizer,
    private val record: AudioRecord,
) {
    companion object {
        const val SAMPLE_RATE = 16000
        private const val BUF_SHORTS = 2048

        fun open(modelDir: File): OfflineSession {
            var model: Model? = null
            var recognizer: Recognizer? = null
            var record: AudioRecord? = null
            try {
                runCatching { LibVosk.setLogLevel(LogLevel.WARNINGS) }
                model = Model(modelDir.absolutePath)
                recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) throw IllegalStateException("设备不支持 16kHz 语音录音")
                val recBuf = maxOf(minBuf, BUF_SHORTS * 2 * 2)
                record = createRecord(recBuf)
                return OfflineSession(model, recognizer, record)
            } catch (e: Throwable) {
                runCatching { record?.release() }
                runCatching { recognizer?.close() }
                runCatching { model?.close() }
                if (e is IllegalStateException) throw e
                throw IllegalStateException("离线识别初始化失败：" + (e.message ?: e.javaClass.simpleName))
            }
        }

        private fun createRecord(bufBytes: Int): AudioRecord {
            // 优先 VOICE_RECOGNITION（针对人声），不可用再退回 MIC
            val sources = intArrayOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
            )
            var lastErr: Throwable? = null
            for (src in sources) {
                try {
                    val r = AudioRecord(
                        src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, bufBytes
                    )
                    if (r.state == AudioRecord.STATE_INITIALIZED) return r
                    r.release()
                } catch (e: Throwable) {
                    lastErr = e
                }
            }
            throw IllegalStateException("无法初始化麦克风录音：" + (lastErr?.message ?: "设备不支持"))
        }
    }

    /**
     * 录音直到 shouldStop() 为真或被取消，返回识别出的完整文本。
     * onPartial 只在文字变化时回调（用于状态条实时显示）。
     */
    fun run(
        shouldStop: () -> Boolean,
        isCancelled: () -> Boolean,
        onPartial: (String) -> Unit,
    ): String {
        val buf = ShortArray(BUF_SHORTS)
        try {
            record.startRecording()
        } catch (e: Throwable) {
            throw IllegalStateException("无法开始录音：" + (e.message ?: e.javaClass.simpleName))
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("无法开始录音：麦克风被占用或权限不足")
        }
        val segments = ArrayList<String>()
        var lastPartial = ""
        while (!shouldStop() && !isCancelled()) {
            val n = record.read(buf, 0, buf.size)
            if (n < 0) throw IllegalStateException("录音读取失败（" + n + "）")
            if (n == 0) continue
            if (recognizer.acceptWaveForm(buf, n)) {
                val t = jsonText(recognizer.getResult())
                if (t.isNotBlank()) segments.add(t)
                if (lastPartial.isNotEmpty()) {
                    lastPartial = ""
                    onPartial("")
                }
            } else {
                val p = jsonText(recognizer.getPartialResult())
                if (p != lastPartial) {
                    lastPartial = p
                    onPartial(p)
                }
            }
        }
        val finalText = jsonText(recognizer.getFinalResult())
        if (finalText.isNotBlank()) segments.add(finalText)
        return OfflineText.join(segments)
    }

    fun close() {
        runCatching { record.stop() }
        runCatching { record.release() }
        runCatching { recognizer.close() }
        runCatching { model.close() }
    }

    private fun jsonText(json: String?): String {
        if (json.isNullOrBlank()) return ""
        return runCatching { JSONObject(json).optString("text", "").trim() }.getOrDefault("")
    }
}
