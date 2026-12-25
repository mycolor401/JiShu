package dev.jishu.agent.core

import android.media.MediaScannerConnection
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

/**
 * 生图 / 生视频的配置与客户端。
 *
 * 为什么单独一份配置而不复用模型档案：模型档案描述的是「对话端点」，它带
 * apiType、上下文窗口、视觉开关这些对话专用字段；而图/视频生成是另一套接口
 * （提交任务 → 轮询 → 下载），key 常常也是另一家的。混在一份档案里会让设置页
 * 出现一堆对对话无意义的字段，也会让「切对话模型」顺手把生图模型切掉。
 *
 * 支持的 provider（都是国内可直连、有免费额度的）：
 *  - zhipu     智谱 bigmodel.cn   `cogview-3-flash`(图) / `cogvideox-flash`(视频)
 *  - dashscope 阿里云百炼          `wanx2.1-t2i-turbo`(图) / `wan2.5-t2v-preview`(视频)
 *  - ark       火山方舟            `doubao-seedream-*`(图) / `doubao-seedance-*`(视频)
 *  - openai    OpenAI 兼容自定义   `{baseUrl}/images/generations`（只支持图）
 */
data class MediaCfg(
    val provider: String,
    val apiKey: String,
    val model: String,
    val baseUrl: String = "",
) {
    val ready: Boolean get() = provider.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()

    /** 缺什么就说什么，别只报「未配置」让人自己猜。 */
    fun missing(): String = when {
        provider.isBlank() -> "未选择 provider"
        apiKey.isBlank() -> "未填 API Key"
        model.isBlank() -> "未填模型名"
        else -> ""
    } ?: ""

    fun effectiveBase(): String = baseUrl.trim().trimEnd('/')

    fun toJson(): JSONObject = JSONObject().apply {
        put("provider", provider)
        // 与模型档案一致：写盘加密，读盘自动解密（明文老数据也能读）
        put("apiKey", SecretStore.seal(apiKey))
        put("model", model)
        put("baseUrl", baseUrl)
    }

    companion object {
        fun fromJson(raw: String, defaultProvider: String, defaultModel: String): MediaCfg {
            if (raw.isBlank()) return MediaCfg(defaultProvider, "", defaultModel)
            return runCatching {
                val o = JSONObject(raw)
                MediaCfg(
                    provider = o.optString("provider").ifBlank { defaultProvider },
                    apiKey = SecretStore.open(o.optString("apiKey")),
                    model = o.optString("model").ifBlank { defaultModel },
                    baseUrl = o.optString("baseUrl"),
                )
            }.getOrDefault(MediaCfg(defaultProvider, "", defaultModel))
        }
    }
}

/** 生成过程的可预期失败（key 错、额度尽、任务失败），消息直接给模型/用户看。 */
class MediaError(message: String) : Exception(message)

/**
 * 是否百炼新一代千问图像模型（qwen-image 系列）。
 *
 * 这类模型走多模态同步端点（multimodal-generation/generation），和老的 wanx 系列
 * 异步端点（text2image/image-synthesis）完全不同。抽成纯函数是为了可单测：
 * 判错端点会 400 "url error"，而且编译期发现不了，必须把规则钉死。
 *
 * 只按前缀判断、忽略大小写：官方命名是 qwen-image-3.0-pro / qwen-image-2.1-turbo 等，
 * 未来出 4.0 也能自动命中，不用每次改代码。
 */
internal fun isQwenImageModel(model: String): Boolean =
    model.trim().startsWith("qwen-image", ignoreCase = true)

/**
 * 是否百炼 wan3.0-video 系列（全能参考视频模型）。
 *
 * wan3.0-video 的参数体系和老的 wan2.x 完全不同：首帧图走 input.media[{type,url}]、
 * parameters 用 resolution/ratio/duration/audio（不再是 size）。判错会 400，
 * 抽成纯函数以便单测钉死。
 */
internal fun isWan3VideoModel(model: String): Boolean =
    model.trim().startsWith("wan3.0-video", ignoreCase = true)

/**
 * 是否百炼 HappyWan 系列（happywan / happywan-prime / happywan-prime-us）。
 *
 * 三个差异点，任一判错都会失败：
 *  1) 域名必须走业务空间专属域名 `{WorkspaceId}.{region}.maas.aliyuncs.com`，
 *     打 dashscope.aliyuncs.com 会 401 InvalidApiKey（实测：key 本身正确也一样）。
 *  2) 首帧图走 input.media[{type:"first_frame", url}]，不是 img_url。
 *  3) parameters 用 resolution/ratio/duration/audio，且建议显式给 reference_task_type=auto。
 */
internal fun isHappyWanModel(model: String): Boolean =
    model.trim().startsWith("happywan", ignoreCase = true)

/**
 * 百炼接口根地址。三种情况，顺序不能乱：
 *  1) 用户显式填了接口地址 → 用它（业务空间专属域名、海外地域都靠这个）；
 *  2) key 以 `sk-sp-` 开头 → Token Plan 专属端点，**必须**走这个域名，
 *     打公共 dashscope.aliyuncs.com 一律 401 InvalidApiKey / Incorrect API key（实测）。
 *     官方文档把这条列为「401 最常见原因」：Token Plan / Coding Plan / 按量付费
 *     三套 Key 与 Base URL 相互隔离，必须配套。
 *  3) 其余 → 按量付费的公共域名。
 */
internal fun dashscopeBase(baseUrl: String, apiKey: String = ""): String {
    val b = baseUrl.trim().trimEnd('/')
    if (b.isNotBlank()) return b
    if (apiKey.trim().startsWith("sk-sp-", ignoreCase = true)) {
        return "https://token-plan.cn-beijing.maas.aliyuncs.com"
    }
    return "https://dashscope.aliyuncs.com"
}

/**
 * 媒体生成的一个阶段快照，通过 `stage` 回调推给调用方（悬浮胶囊 / 通知栏）。
 *
 * 为什么从 `(String) -> Unit` 换成结构体：调用方原先只能拿到一句话，
 * 于是「提交 → 排队 → 下载」这三段在卡片上永远显示成一串互相覆盖的字符串，
 * 既不知道走到第几段，也没法把「同一段」的秒数增量刷新而不重建整行。
 *
 * @param key   阶段标识，同一 key 的多次回调视为**同一段**的进展（不新增步骤）
 * @param label 给人看的阶段名
 * @param waitedSec 该阶段已等待秒数；<0 表示不适用
 */
data class MediaStage(
    val key: String,
    val label: String,
    val waitedSec: Int = -1,
)

/**
 * 把用户填的分辨率字符串（如 1280x720）映射到 wan3 的档位参数。
 * wan3 只认 1080P / 720P / 480P 三档，不接受具体像素。
 */
internal fun videoResolution(size: String?): String {
    val s = size?.trim()?.lowercase().orEmpty()
    return when {
        s.contains("480") -> "480P"
        s.contains("720") -> "720P"
        else -> "1080P" // 官方默认，也是 1080/2K/4K/自定义尺寸的收敛档
    }
}

object MediaGen {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    /**
     * 这类接口的响应上限（24MB）。
     *
     * 不能沿用 BodyLimit 的 4MB 默认值：OpenAI 兼容端点（尤其 gpt-image-1）默认回
     * `b64_json`，一张 1024×1024 PNG 的 base64 就有 3–5MB，超过 4MB 会被截断 →
     * JSONObject 解析失败 → 报「返回不是 JSON」，生图直接坏掉。
     * 24MB 仍是有界的（一张图最大也就这个量级），但不再误伤正常响应。
     */
    private const val MAX_RESP_BYTES = 24 * 1024 * 1024

    /** 下载产物（图/视频字节）的上限。视频是最胖的产物，128MB 足够。 */
    private const val MAX_MEDIA_BYTES = 128 * 1024 * 1024

    /**
     * 生成请求可能挂几分钟（视频），callTimeout 必须为 0，
     * 否则 OkHttp 会按「整次调用」计时把正常的长任务掐断。
     */
    private val http = Http.derived(connectSeconds = 20, readSeconds = 120, writeSeconds = 60, callSeconds = 0)

    /* ==================== 图片 ==================== */

    /**
     * 生成一张图，返回图片字节。
     *
     * @param stage 阶段性提示（提交中 / 排队中 / 下载中），调用方用来刷悬浮胶囊与通知
     */
    suspend fun image(cfg: MediaCfg, prompt: String, size: String?, stage: (MediaStage) -> Unit): ByteArray {
        if (!cfg.ready) throw MediaError("生图未配置：${cfg.missing()}（在 设置 → 生图与生视频 里填）")
        val sz = size?.takeIf { it.isNotBlank() } ?: defaultSize(cfg.provider)
        stage(MediaStage("submit", "提交生图任务"))
        return when (cfg.provider) {
            "zhipu" -> {
                val r = post(
                    "https://open.bigmodel.cn/api/paas/v4/images/generations",
                    cfg.apiKey,
                    JSONObject().apply {
                        put("model", cfg.model)
                        put("prompt", prompt)
                        put("size", sz)
                    },
                )
                val url = r.optJSONArray("data")?.optJSONObject(0)?.optString("url").orEmpty()
                if (url.isBlank()) throw MediaError("智谱未返回图片地址：${r.toString().take(200)}")
                stage(MediaStage("download", "下载图片"))
                download(url)
            }

            "dashscope" -> {
                // 根地址按 key 前缀判定：sk-sp- 是 Token Plan 专属端点，与公共域名互不通用。
                // 生图也走同一套判定，避免「视频通了、图还 401」。
                val base = dashscopeBase(cfg.baseUrl, cfg.apiKey)
                // qwen-image 系列（含 qwen-image-3.0-pro）走新一代多模态端点，同步调用：
                // 官方已把这些新模型迁到 multimodal-generation/generation，
                // 旧的 text2image/image-synthesis 只对 wanx 系列有效——
                // 拿新模型打老端点会 400 "url error, please check url!"（实测）。
                if (isQwenImageModel(cfg.model)) {
                    stage(MediaStage("submit", "提交生图任务"))
                    val r = post(
                        "$base/api/v1/services/aigc/multimodal-generation/generation",
                        cfg.apiKey,
                        JSONObject().apply {
                            put("model", cfg.model)
                            put("input", JSONObject().apply {
                                put("messages", org.json.JSONArray().put(
                                    JSONObject().apply {
                                        put("role", "user")
                                        put("content", org.json.JSONArray().put(
                                            JSONObject().put("text", prompt)
                                        ))
                                    }
                                ))
                            })
                            put("parameters", JSONObject().apply {
                                put("prompt_extend", true)
                                // 官方文档：格式「宽*高」，qwen-image-3.0/2.1 支持 512*512~2048*2048。
                                // 调用方可能传 1024x1024，这里统一把 x 换成 *
                                put("size", sz.replace('x', '*'))
                            })
                        },
                    )
                    // 同步返回：output.choices[0].message.content[] 里找 {"image": url}
                    val content = r.optJSONObject("output")
                        ?.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optJSONArray("content")
                    val url = (0 until (content?.length() ?: 0))
                        .mapNotNull { i -> content?.optJSONObject(i)?.optString("image")?.takeIf { s -> s.isNotBlank() } }
                        .firstOrNull().orEmpty()
                    if (url.isBlank()) throw MediaError("百炼未返回图片：${r.toString().take(240)}")
                    stage(MediaStage("download", "下载图片"))
                    download(url)
                } else {
                    // wanx 系列仍走老的异步接口（提交任务 → 轮询 → 下载）
                    val r = post(
                        "$base/api/v1/services/aigc/text2image/image-synthesis",
                        cfg.apiKey,
                        JSONObject().apply {
                            put("model", cfg.model)
                            put("input", JSONObject().put("prompt", prompt))
                            put("parameters", JSONObject().apply {
                                put("size", sz.replace('x', '*'))
                                put("n", 1)
                            })
                        },
                        mapOf("X-DashScope-Async" to "enable"),
                    )
                    val taskId = r.optJSONObject("output")?.optString("task_id").orEmpty()
                    if (taskId.isBlank()) throw MediaError("百炼未返回 task_id：${r.toString().take(200)}")
                    val url = pollDashscope(cfg.apiKey, taskId, 300, dashscopeBase(cfg.baseUrl, cfg.apiKey), stage) { out ->
                        out.optJSONArray("results")?.optJSONObject(0)?.optString("url").orEmpty()
                    }
                    stage(MediaStage("download", "下载图片"))
                    download(url)
                }
            }

            "ark" -> {
                val r = post(
                    "https://ark.cn-beijing.volces.com/api/v3/images/generations",
                    cfg.apiKey,
                    JSONObject().apply {
                        put("model", cfg.model)
                        put("prompt", prompt)
                        put("size", sz)
                        put("response_format", "url")
                    },
                )
                val d = r.optJSONArray("data")?.optJSONObject(0)
                val b64 = d?.optString("b64_json").orEmpty()
                if (b64.isNotBlank()) return Base64.decode(b64, Base64.DEFAULT)
                val url = d?.optString("url").orEmpty()
                if (url.isBlank()) throw MediaError("方舟未返回图片：${r.toString().take(200)}")
                stage(MediaStage("download", "下载图片"))
                download(url)
            }

            else -> {
                // openai 兼容自定义端点：{base}/images/generations
                val base = cfg.effectiveBase().ifBlank { "https://api.openai.com/v1" }
                val r = post(
                    "$base/images/generations",
                    cfg.apiKey,
                    JSONObject().apply {
                        put("model", cfg.model)
                        put("prompt", prompt)
                        put("n", 1)
                        put("size", sz)
                    },
                )
                val d = r.optJSONArray("data")?.optJSONObject(0)
                val b64 = d?.optString("b64_json").orEmpty()
                if (b64.isNotBlank()) return Base64.decode(b64, Base64.DEFAULT)
                val url = d?.optString("url").orEmpty()
                if (url.isBlank()) throw MediaError("端点未返回图片：${r.toString().take(200)}")
                stage(MediaStage("download", "下载图片"))
                download(url)
            }
        }
    }

    /* ==================== 视频 ==================== */

    /**
     * 生成一段视频，返回视频字节（常见 2–10MB）。
     *
     * 所有 provider 都是「先提交拿 task id，再轮询」。轮询间隔从 3 秒逐步放宽到 10 秒：
     * 前 30 秒变化最快，盯着看有意义；之后只是在等，缩下来省流量和电。
     */
    suspend fun video(
        cfg: MediaCfg,
        prompt: String,
        imagePath: String?,
        duration: Int,
        size: String?,
        stage: (MediaStage) -> Unit,
    ): ByteArray {
        if (!cfg.ready) throw MediaError("生视频未配置：${cfg.missing()}（在 设置 → 生图与生视频 里填）")

        return when (cfg.provider) {
            "zhipu" -> {
                val body = JSONObject().apply {
                    put("model", cfg.model)
                    put("prompt", prompt)
                    put("with_audio", false)
                    if (!imagePath.isNullOrBlank()) put("image_url", fileToDataUrl(imagePath))
                }
                stage(MediaStage("submit", "提交视频任务"))
                val r = post("https://open.bigmodel.cn/api/paas/v4/videos/generations", cfg.apiKey, body)
                val id = r.optString("id").orEmpty()
                if (id.isBlank()) throw MediaError("智谱未返回任务 id：${r.toString().take(200)}")
                val url = poll(
                    url = "https://open.bigmodel.cn/api/paas/v4/async-result/$id",
                    apiKey = cfg.apiKey,
                    timeoutSec = 600,
                    stage = stage,
                ) { o ->
                    when (o.optString("task_status").uppercase()) {
                        "SUCCESS" -> o.optJSONArray("video_result")?.optJSONObject(0)?.optString("url").orEmpty()
                            .ifBlank { null }
                        "FAIL" -> throw MediaError("智谱生成失败：${o.toString().take(200)}")
                        else -> null
                    }
                } ?: throw MediaError("智谱超时未产出视频")
                stage(MediaStage("download", "下载视频"))
                download(url)
            }

            "dashscope" -> {
                stage(MediaStage("submit", "提交视频任务"))
                // 域名三档（见 dashscopeBase）：自定义 > sk-sp- 的 Token Plan 端点 > 公共域名。
                // 之前写死公共域名，导致 Token Plan 的 sk-sp- key 直接 401 InvalidApiKey，
                // 而官方文档把「用了百炼通用 Base URL」列为 401 最常见原因。
                val base = dashscopeBase(cfg.baseUrl, cfg.apiKey)
                val endpoint = "$base/api/v1/services/aigc/video-generation/video-synthesis"
                val happy = isHappyWanModel(cfg.model)
                val wan3 = isWan3VideoModel(cfg.model)
                // HappyWan 只认业务空间专属域名。Token Plan 端点也是 maas.aliyuncs.com 体系，
                // 所以这里只拦「回落到了公共 dashscope 域名」这一种情况。
                if (happy && base.contains("dashscope.aliyuncs.com")) {
                    throw MediaError(
                        "HappyWan 只能用业务空间专属域名，请在 设置 → 生图与生视频 → 生视频 → 接口地址 " +
                            "填 https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com（WorkspaceId 在百炼控制台业务空间页）"
                    )
                }
                if (wan3 || happy) {
                    // wan3.0-video / happywan 是全能参考模型，参数体系与老 wan2.x 不同：
                    //  - 首帧图走 input.media[{type:"first_frame", url}]，不是 img_url
                    //  - parameters 用 resolution/ratio/duration/audio，不是 size
                    //  - 端点仍是 video-synthesis，但必须带 X-DashScope-Async: enable
                    val input = JSONObject().put("prompt", prompt)
                    if (!imagePath.isNullOrBlank()) {
                        input.put("media", org.json.JSONArray().put(
                            JSONObject().apply {
                                put("type", "first_frame")
                                put("url", fileToDataUrl(imagePath))
                            }
                        ))
                    }
                    val r = post(
                        endpoint,
                        cfg.apiKey,
                        JSONObject().apply {
                            put("model", cfg.model)
                            put("input", input)
                            put("parameters", JSONObject().apply {
                                // 只给首帧图时任务类型必须是 auto，否则参考模式会要求 reference_image
                                put("reference_task_type", "auto")
                                put("resolution", videoResolution(size))
                                put("ratio", "adaptive")
                                put("duration", duration.coerceIn(2, 30))
                                // happywan 默认带声音；文生视频没有音频轨只会白占体积，关掉
                                put("audio", false)
                            })
                        },
                        mapOf("X-DashScope-Async" to "enable"),
                    )
                    val taskId = r.optJSONObject("output")?.optString("task_id").orEmpty()
                    if (taskId.isBlank()) throw MediaError("百炼未返回 task_id：${r.toString().take(200)}")
                    val url = pollDashscope(cfg.apiKey, taskId, 900, base, stage) { out ->
                        out.optString("video_url").orEmpty()
                    }
                    stage(MediaStage("download", "下载视频"))
                    download(url)
                } else {
                    val input = JSONObject().put("prompt", prompt)
                    if (!imagePath.isNullOrBlank()) input.put("img_url", fileToDataUrl(imagePath))
                    val r = post(
                        endpoint,
                        cfg.apiKey,
                        JSONObject().apply {
                            put("model", cfg.model)
                            put("input", input)
                            put("parameters", JSONObject().apply {
                                put("size", (size ?: "1280*720").replace('x', '*'))
                                put("duration", duration.coerceIn(2, 10))
                            })
                        },
                        mapOf("X-DashScope-Async" to "enable"),
                    )
                    val taskId = r.optJSONObject("output")?.optString("task_id").orEmpty()
                    if (taskId.isBlank()) throw MediaError("百炼未返回 task_id：${r.toString().take(200)}")
                    val url = pollDashscope(cfg.apiKey, taskId, 600, base, stage) { out ->
                        out.optString("video_url").orEmpty()
                    }
                    stage(MediaStage("download", "下载视频"))
                    download(url)
                }
            }

            "ark" -> {
                val content = org.json.JSONArray()
                content.put(JSONObject().apply {
                    put("type", "text")
                    put("text", prompt)
                })
                if (!imagePath.isNullOrBlank()) {
                    content.put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", fileToDataUrl(imagePath)))
                    })
                }
                stage(MediaStage("submit", "提交视频任务"))
                val r = post(
                    "https://ark.cn-beijing.volces.com/api/v3/contents/generations/tasks",
                    cfg.apiKey,
                    JSONObject().apply {
                        put("model", cfg.model)
                        put("content", content)
                    },
                )
                val id = r.optString("id").orEmpty()
                if (id.isBlank()) throw MediaError("方舟未返回任务 id：${r.toString().take(200)}")
                val url = poll(
                    url = "https://ark.cn-beijing.volces.com/api/v3/contents/generations/tasks/$id",
                    apiKey = cfg.apiKey,
                    timeoutSec = 600,
                    stage = stage,
                ) { o ->
                    when (o.optString("status").lowercase()) {
                        "succeeded" -> o.optJSONObject("content")?.optString("video_url")?.ifBlank { null }
                        "failed", "cancelled" -> throw MediaError(
                            "方舟生成失败：${o.optJSONObject("error")?.optString("message") ?: o.toString().take(160)}"
                        )
                        else -> null
                    }
                } ?: throw MediaError("方舟超时未产出视频")
                stage(MediaStage("download", "下载视频"))
                download(url)
            }

            else -> throw MediaError(
                "provider「${cfg.provider}」不支持生视频。可选：zhipu / dashscope / ark"
            )
        }
    }

    /* ==================== 落盘 ==================== */

    /** 图片落 /sdcard/Pictures/JiShu，视频落 /sdcard/Movies/JiShu，并通知相册刷新。 */
    fun save(bytes: ByteArray, dir: String, prefix: String, ext: String): File {
        val d = File(dir)
        if (!d.isDirectory && !d.mkdirs()) throw MediaError("无法创建目录 $dir（检查「所有文件访问权限」）")
        val f = File(d, "${prefix}_${ts()}.$ext")
        f.writeBytes(bytes)
        return f
    }

    /** 让相册/图库立刻能看到新文件，不刷的话要等系统下次扫描。 */
    fun scan(ctx: android.content.Context, f: File) {
        runCatching {
            MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null) { _, _ -> }
        }
    }

    /** 读图片宽高（只解边界，不占内存）；读不出来返回 null。 */
    fun imageSizeOf(f: File): Pair<Int, Int>? = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }.getOrNull()

    /* ==================== 自测 ==================== */

    /**
     * 生图自测：真发一次最小请求。
     *
     * 为什么不用「查模型列表」代替：这些厂商的生成接口都不在 /models 里列，
     * 能列出来的只有对话模型，测了也证明不了生图 key 有效。只有真跑一次才算数。
     */
    suspend fun selfTestImage(cfg: MediaCfg): String {
        if (!cfg.ready) return "✗ 配置不全：${cfg.missing()}"
        return runCatching {
            val b = image(cfg, "a small green dot on white background", "1024x1024") {}
            if (b.isEmpty()) "✗ 返回空图片" else "✓ 通过：拿到 ${b.size / 1024}KB 图片"
        }.getOrElse { "✗ ${it.message ?: it.javaClass.simpleName}" }
    }

    /** 生视频自测：只提交不下载（下载一个几 MB 的视频对判断「配置对不对」没有额外信息）。 */
    suspend fun selfTestVideo(cfg: MediaCfg): String {
        if (!cfg.ready) return "✗ 配置不全：${cfg.missing()}"
        if (cfg.provider == "openai") return "✗ 自定义端点没有通用视频协议，请选智谱/百炼/方舟"
        return runCatching {
            val body = when (cfg.provider) {
                "zhipu" -> JSONObject().apply {
                    put("model", cfg.model); put("prompt", "test"); put("with_audio", false)
                }
                "dashscope" -> JSONObject().apply {
                    put("model", cfg.model)
                    put("input", JSONObject().put("prompt", "一只小猫在草地上奔跑"))
                    // wan3.0-video / happywan 的参数体系和老 wan2.x 不同，自测也要用新格式，
                    // 否则「测生视频」会拿对的地址配错的参数，报 400 让人误判 key 有问题
                    put("parameters", if (isWan3VideoModel(cfg.model) || isHappyWanModel(cfg.model)) {
                        JSONObject().apply {
                            put("reference_task_type", "auto")
                            put("resolution", "480P")   // 最小档，省钱
                            put("ratio", "adaptive")
                            put("duration", 2)
                            put("audio", false)
                        }
                    } else {
                        JSONObject().apply {
                            put("size", "1280*720")
                            put("duration", 2)
                        }
                    })
                }
                else -> JSONObject().apply {
                    put("model", cfg.model)
                    put("content", org.json.JSONArray().put(JSONObject().apply {
                        put("type", "text"); put("text", "test")
                    }))
                }
            }
            val (url, headers) = when (cfg.provider) {
                "zhipu" -> "https://open.bigmodel.cn/api/paas/v4/videos/generations" to mapOf<String, String>()
                "dashscope" -> "${dashscopeBase(cfg.baseUrl, cfg.apiKey)}/api/v1/services/aigc/video-generation/video-synthesis" to
                    mapOf("X-DashScope-Async" to "enable")
                else -> "https://ark.cn-beijing.volces.com/api/v3/contents/generations/tasks" to mapOf()
            }
            val r = post(url, cfg.apiKey, body, headers)
            val id = r.optString("id").ifBlank {
                r.optJSONObject("output")?.optString("task_id").orEmpty()
            }
            if (id.isBlank()) "✗ 未返回任务 id：${r.toString().take(160)}"
            else "✓ 通过：任务已受理（$id），说明 key 与模型名有效"
        }.getOrElse { "✗ ${it.message ?: it.javaClass.simpleName}" }
    }

    /* ==================== 底层 ==================== */

    private suspend fun post(
        url: String,
        apiKey: String,
        body: JSONObject,
        headers: Map<String, String> = emptyMap(),
    ): JSONObject = withContext(Dispatchers.IO) {
        val b = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Accept", "application/json")
            .post(body.toString().toRequestBody(JSON))
        headers.forEach { (k, v) -> b.addHeader(k, v) }
        http.newCall(b.build()).execute().use { resp ->
            // 有上限地读（见 BodyLimit）：对方给多大就吃多大那种写法会 OOM。
            // 上限用 24MB 不是 4MB —— 这条响应里可能装着 b64_json 图片（见 MAX_RESP_BYTES）
            val text = BodyLimit.readResponse(resp, MAX_RESP_BYTES).text
            if (!resp.isSuccessful) {
                throw MediaError("HTTP ${resp.code}：${text.take(240).ifBlank { "(空响应)" }}")
            }
            runCatching { JSONObject(text) }.getOrElse {
                throw MediaError("返回不是 JSON：${text.take(240)}")
            }
        }
    }

    /**
     * 下载生成的图片/视频字节。
     *
     * 原来直接 `body.bytes()` —— 响应多大就吃多大，一个恶意端点（或一段
     * 「让模型去生成一个指向超大文件的 URL」的提示注入）能直接把堆撑爆。
     * 这里按流读并加上限：视频是最胖的产物，给到 128MB 足够，
     * 超出即报错而不是继续吞内存。
     */
    private suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        if (url.isBlank()) throw MediaError("下载地址为空")
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw MediaError("下载失败 HTTP ${resp.code}")
            val body = resp.body ?: throw MediaError("下载响应为空")
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_MEDIA_BYTES) {
                        throw MediaError("下载内容超过 ${MAX_MEDIA_BYTES / 1024 / 1024}MB 上限，已中止")
                    }
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        }
    }

    /** 百炼的任务轮询：图片与视频共用一个任务接口，只是成功后的字段不同。 */
    private suspend fun pollDashscope(
        apiKey: String,
        taskId: String,
        timeoutSec: Int,
        base: String,
        stage: (MediaStage) -> Unit,
        extract: (JSONObject) -> String,
    ): String {
        val url = poll(url = "$base/api/v1/tasks/$taskId", apiKey = apiKey, timeoutSec = timeoutSec, stage = stage) { o ->
            val out = o.optJSONObject("output") ?: return@poll null
            when (out.optString("task_status").uppercase()) {
                "SUCCEEDED" -> extract(out).ifBlank { null }
                "FAILED", "CANCELED" -> throw MediaError(
                    "百炼生成失败：${o.optString("message").ifBlank { out.toString().take(160) }}"
                )
                else -> null
            }
        }
        return url ?: throw MediaError("百炼超时未产出结果")
    }

    /** 通用轮询：block 返回非空即完成；抛 MediaError 即失败；超时返回 null。 */
    private suspend fun poll(
        url: String,
        apiKey: String,
        timeoutSec: Int,
        stage: (MediaStage) -> Unit,
        block: (JSONObject) -> String?,
    ): String? {
        val deadline = System.currentTimeMillis() + timeoutSec * 1000L
        var waited = 0
        while (System.currentTimeMillis() < deadline) {
            delay(if (waited < 30_000) 3_000L else 8_000L)
            waited += if (waited < 30_000) 3 else 8
            stage(MediaStage("poll", "等待生成", waited))
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Accept", "application/json")
                .get()
                .build()
            val o = withContext(Dispatchers.IO) {
                http.newCall(req).execute().use { resp ->
                    val text = BodyLimit.readResponse(resp).text
                    if (!resp.isSuccessful) throw MediaError("查询任务失败 HTTP ${resp.code}：${text.take(160)}")
                    runCatching { JSONObject(text) }.getOrElse { JSONObject() }
                }
            }
            block(o)?.let { return it }
        }
        return null
    }

    private fun defaultSize(provider: String): String = when (provider) {
        "dashscope" -> "1024*1024"
        else -> "1024x1024"
    }

    /** 首帧图传 base64 data URL：各家视频接口都认这个形态，免去先上传文件。 */
    private fun fileToDataUrl(path: String): String {
        val f = File(path)
        if (!f.isFile) throw MediaError("首帧图不存在：$path")
        if (f.length() > 8L * 1024 * 1024) throw MediaError("首帧图太大（${f.length() / 1024}KB），请先压缩到 8MB 以内")
        val ext = f.extension.lowercase().ifBlank { "png" }
        val mime = if (ext == "jpg") "jpeg" else ext
        val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        return "data:image/$mime;base64,$b64"
    }

    private fun ts(): String {
        val sdf = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
        return sdf.format(java.util.Date())
    }
}
