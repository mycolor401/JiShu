package dev.jishu.agent.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 把模型回复整理成适合朗读的纯文本：去 Markdown 标记、链接留文字、代码围栏去掉。
 * 纯函数，方便在 JVM 单测里直接验证（不触碰 Android TextToSpeech）。
 */
fun stripForSpeech(markdown: String): String {
    val out = StringBuilder()
    var inCode = false
    var i = 0
    val lines = markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    while (i < lines.size) {
        val rawLine = lines[i]
        val trimmed = rawLine.trimStart()
        if (trimmed.startsWith("```")) {
            inCode = !inCode
            i += 1
            continue
        }
        var line = rawLine
        if (!inCode) {
            // 表格分隔线 / 水平线不读
            if (Regex("^\\s*\\|?[\\s:|-]+\\|?\\s*$").matches(line) && line.contains('-')) {
                i += 1
                continue
            }
            if (Regex("^\\s*([-*_])\\1{2,}\\s*$").matches(line)) {
                i += 1
                continue
            }
            line = Regex("!\\[([^\\]]*)\\]\\([^)]*\\)").replace(line) { m ->
                m.groupValues[1].ifBlank { "图片" }
            }
            line = Regex("\\[([^\\]]+)\\]\\([^)]*\\)").replace(line) { m -> m.groupValues[1] }
            line = line.replace(Regex("`([^`]*)`"), "\$1")
            line = line.replace(Regex("^\\s{0,3}#{1,6}\\s+"), "")
            line = line.replace(Regex("^\\s*>+\\s?"), "")
            line = line.replace(Regex("^\\s*[-*+]\\s+"), "")
            line = line.replace(Regex("^\\s*\\d+[.)]\\s+"), "")
            line = line.replace("**", "").replace("__", "").replace("~~", "")
            line = line.replace(Regex("<[^>]+>"), "")
            if (line.contains('|')) {
                line = line.split('|').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("，")
            }
        }
        out.append(line).append("\n")
        i += 1
    }
    return out.toString()
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
}

/** 按最大长度切分朗读文本，尽量在换行/句号处断句（TextToSpeech 单次输入有上限）。 */
fun chunkForSpeech(text: String, maxLen: Int = 3500): List<String> {
    val safeMax = maxLen.coerceAtLeast(200)
    if (text.length <= safeMax) return listOf(text).filter { it.isNotBlank() }
    val out = ArrayList<String>()
    var rest = text.trim()
    while (rest.length > safeMax) {
        var cut = rest.lastIndexOf('\n', safeMax)
        if (cut < safeMax / 2) cut = rest.lastIndexOf('。', safeMax)
        if (cut < safeMax / 2) cut = rest.lastIndexOf('，', safeMax)
        if (cut < safeMax / 2) cut = safeMax else cut += 1
        val piece = rest.substring(0, cut).trim()
        if (piece.isNotEmpty()) out.add(piece)
        rest = rest.substring(cut).trim()
    }
    if (rest.isNotEmpty()) out.add(rest)
    return out
}

/**
 * 系统 TextToSpeech 封装（中文朗读）。
 * 初始化失败静默降级：speak 返回 false，由 UI 给一句提示，不崩。
 */
class Tts(ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var failed = false
    private var pending: Pair<String, (() -> Unit)?>? = null
    private var seq = 0

    init {
        runCatching {
            tts = TextToSpeech(ctx.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    main.post {
                        val t = tts
                        if (t != null) {
                            runCatching { t.language = Locale.SIMPLIFIED_CHINESE }
                            runCatching { t.setSpeechRate(1.0f) }
                            ready = true
                            failed = false
                            val p = pending
                            pending = null
                            if (p != null) speakNow(p.first, p.second)
                        }
                    }
                } else {
                    failed = true
                    val p = pending
                    pending = null
                    main.post { p?.second?.invoke() }
                }
            }
        }.onFailure { failed = true }
    }

    /** 朗读；返回 false 表示引擎不可用/内容为空。onDone 在主线程回调。 */
    fun speak(text: String, onDone: (() -> Unit)? = null): Boolean {
        val plain = stripForSpeech(text)
        if (plain.isBlank()) return false
        if (failed) return false
        if (!ready) {
            pending = plain to onDone
            return true
        }
        speakNow(plain, onDone)
        return true
    }

    private fun speakNow(plain: String, onDone: (() -> Unit)?) {
        val engine = tts
        if (engine == null) {
            onDone?.invoke()
            return
        }
        runCatching {
            engine.stop()
            val chunks = chunkForSpeech(plain)
            if (chunks.isEmpty()) {
                onDone?.invoke()
                return
            }
            val idBase = "jishu-${++seq}"
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == idBase) main.post { onDone?.invoke() }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == idBase) main.post { onDone?.invoke() }
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == idBase) main.post { onDone?.invoke() }
                }
            })
            var allOk = true
            for ((idx, c) in chunks.withIndex()) {
                val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val id = if (idx == chunks.lastIndex) idBase else "$idBase-$idx"
                if (engine.speak(c, mode, null, id) != TextToSpeech.SUCCESS) {
                    allOk = false
                    break
                }
            }
            if (!allOk) {
                // 任一分段提交失败：停掉已排队的朗读并通知完成，避免 talking 状态卡住高亮
                runCatching { engine.stop() }
                main.post { onDone?.invoke() }
            }
        }.onFailure { main.post { onDone?.invoke() } }
    }

    fun stop() {
        // 清掉尚未初始化的待播任务：否则引擎初始化完成后仍会把已停止的内容读出来
        pending = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        pending = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }
}
