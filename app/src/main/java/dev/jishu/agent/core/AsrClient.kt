package dev.jishu.agent.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * OpenAI 兼容语音转写（POST {baseUrl}/audio/transcriptions）。
 *
 * 复用所选模型档案的 baseUrl 与 Key（Key 不落日志、不进错误文案）；
 * 超时 60s，错误信息映射成人话，方便直接在语音条上提示用户。
 */
class AsrClient(private val prefs: Prefs) {

    /** 选用于转写的档案：优先「语音设置里选的」→ 当前激活档案 → 第一个有 Key 的档案。 */
    fun pickProfile(): ModelProfile? {
        val profiles = prefs.profiles
        val selectedId = prefs.voiceAsrProfileId
        if (selectedId.isNotBlank()) {
            val chosen = profiles.firstOrNull { it.id == selectedId }
            if (chosen != null) {
                return chosen.takeIf { it.baseUrl.isNotBlank() && it.apiKey.isNotBlank() }
            }
        }
        return profiles.firstOrNull { it.id == prefs.activeProfileId && it.baseUrl.isNotBlank() && it.apiKey.isNotBlank() }
            ?: profiles.firstOrNull { it.baseUrl.isNotBlank() && it.apiKey.isNotBlank() }
    }

    fun hasProfile(): Boolean = pickProfile() != null

    /**
     * 上传录音并返回转写文本。阻塞调用，调用方放到 IO 线程。
     * 失败抛 IllegalStateException，message 已是给用户看的人话。
     */
    fun transcribe(
        file: File,
        profile: ModelProfile,
        languageTag: String = prefs.voiceLanguage,
        model: String = prefs.voiceAsrModel,
    ): String {
        if (!file.isFile || file.length() <= 0L) throw IllegalStateException("录音文件为空，请重试")
        val modelName = model.trim().ifBlank { "whisper-1" }
        val lang = languageTag.trim().takeIf { it.isNotBlank() }?.substringBefore('-')?.lowercase().orEmpty()
        val body = try {
            MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", file.name, file.asRequestBody("audio/mp4".toMediaType()))
                .addFormDataPart("model", modelName)
                .addFormDataPart("response_format", "json")
                .apply { if (lang.isNotBlank()) addFormDataPart("language", lang) }
                .build()
        } catch (e: Exception) {
            throw IllegalStateException("读取录音失败：${e.message ?: e.javaClass.simpleName}")
        }
        val req = Request.Builder()
            .url(Endpoints.transcriptions(profile.baseUrl))
            .header("Authorization", "Bearer ${profile.apiKey}")
            .post(body)
            .build()
        val client = Http.derived(connectSeconds = 15, readSeconds = 60, writeSeconds = 60, callSeconds = 70)
        val resp = try {
            client.newCall(req).execute()
        } catch (e: java.net.SocketTimeoutException) {
            throw IllegalStateException("转写超时，请检查网络后重试")
        } catch (e: java.net.UnknownHostException) {
            throw IllegalStateException("网络不可用或域名解析失败，无法转写")
        } catch (e: Exception) {
            throw IllegalStateException("网络错误，转写失败：${e.message ?: e.javaClass.simpleName}")
        }
        resp.use { r ->
            val raw = runCatching { r.body?.string().orEmpty() }.getOrDefault("")
            if (!r.isSuccessful) {
                throw IllegalStateException(friendlyError(r.code, raw, profile.apiKey, modelName))
            }
            val text = runCatching { JSONObject(raw).optString("text").trim() }.getOrNull().orEmpty()
            if (text.isNotBlank()) return text
            val plain = raw.trim()
            if (plain.isNotEmpty() && !plain.startsWith("{")) return plain
            throw IllegalStateException("转写结果为空，请检查「设置 → 语音」里的转写模型名（当前 $modelName）")
        }
    }

    private fun friendlyError(code: Int, raw: String, apiKey: String, model: String): String {
        var detail = runCatching {
            val o = JSONObject(raw)
            val err = o.opt("error")
            when (err) {
                is JSONObject -> err.optString("message")
                is String -> err
                else -> o.optString("message")
            }
        }.getOrNull().orEmpty()
        if (detail.isBlank()) detail = raw
        if (apiKey.isNotBlank()) detail = detail.replace(apiKey, "***")
        detail = detail.replace(Regex("\\s+"), " ").trim().take(120)
        val base = when (code) {
            400 -> "转写失败（400）：${detail.ifBlank { "请求参数不被端点接受，请检查转写模型名 $model" }}"
            401, 403 -> "转写失败：API Key 无效或无权限（$code）"
            404 -> "转写失败：端点不支持音频转写（404），请在「设置 → 语音」换一个 ASR 档案或模型"
            413 -> "转写失败：录音文件过大（413）"
            429 -> "转写失败：请求太频繁（429），稍后再试"
            in 500..599 -> "转写服务暂时不可用（$code）"
            else -> "转写失败（$code）${if (detail.isNotBlank()) "：$detail" else ""}"
        }
        return base
    }
}
