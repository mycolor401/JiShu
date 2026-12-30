package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolResult
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.TOOL_OUTPUT_SOFT_LIMIT
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import dev.jishu.agent.core.trimToolOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 工具执行异常：消息直接回灌给模型，让它自我修正。 */
class ToolError(message: String) : Exception(message)

interface Tool {
    val spec: ToolSpec
    suspend fun run(args: JSONObject, rt: ToolRuntime): String

    /** 同一工具不同参数风险不同（例如 sh 带 root=true 就该升级审批）。 */
    fun riskFor(args: JSONObject): Risk = spec.risk

    /**
     * 工具返回的文本是否算成功。
     *
     * 默认 true：绝大多数工具失败时抛异常，由 ToolRegistry 统一记成失败；
     * 但 sh / build_apk / sysctl 这类需要把完整输出（退出码、日志）交回模型的工具，
     * 失败时只写在文本里而不抛异常——它们必须覆盖这里，否则失败会被当成成功，
     * 导致 FAIL_HINT 不追加、同参连败闸门与监督器的 STUCK / BUILD_FAIL 全部失灵。
     */
    fun successOf(output: String): Boolean = true
}

// ---------- JSON Schema 小 DSL ----------

fun prop(type: String, desc: String, enum: List<String>? = null): JSONObject = JSONObject().apply {
    put("type", type)
    put("description", desc)
    if (enum != null) put("enum", JSONArray().apply { enum.forEach { put(it) } })
}

/**
 * 组装工具参数的 JSON Schema。
 *
 * 注意 [additional] 默认 **不输出** `additionalProperties` 字段：
 * 44 个工具每个都带一份 `"additionalProperties":false` 纯属浪费（约 1.3k 字符/轮），
 * 而 OpenAI 兼容端点默认就不禁止额外字段 —— 显式 false 只在个别端点上有严格校验收益。
 * 真需要严格校验时再传 true 显式打开。
 */
fun objectSchema(
    props: Map<String, JSONObject>,
    required: List<String>,
    additional: Boolean = false,
): JSONObject = JSONObject().apply {
    put("type", "object")
    put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
    if (required.isNotEmpty()) put("required", JSONArray().apply { required.forEach { put(it) } })
    if (additional) put("additionalProperties", true)
}

// ---------- 注册表 ----------

class ToolRegistry(tools: List<Tool>) {
    /** 用同步包装，因为 MCP 工具会在后台刷新时动态增删 */
    private val map = java.util.Collections.synchronizedMap(LinkedHashMap<String, Tool>())

    init {
        tools.forEach { t ->
            require(!map.containsKey(t.spec.name)) { "重复的工具名：${t.spec.name}" }
            map[t.spec.name] = t
        }
    }

    /**
     * 工具定义快照。registry 构造后内容基本不变，缓存一份避免 activeSpecs() 每轮
     * 都 synchronized + 重建 List；register() 运行期补注册时会失效缓存，不会漏工具。
     */
    private var specsCache: List<ToolSpec>? = null

    val specs: List<ToolSpec>
        get() = specsCache ?: synchronized(map) {
            specsCache ?: map.values.map { it.spec }.also { specsCache = it }
        }

    /** 运行期补注册（MCP 工具拉回来后灌入）。 */
    fun register(tool: Tool) {
        synchronized(map) {
            require(!map.containsKey(tool.spec.name)) { "重复的工具名：${tool.spec.name}" }
            map[tool.spec.name] = tool
        }
        specsCache = null // 新工具进来了，快照失效，下次访问重建
    }

    /** 按名取工具实例（用于运行期注入自引用等场景）；不存在返回 null */
    fun tool(name: String): Tool? = map[name]

    /**
     * 用一组新工具替换某前缀下的全部旧工具。
     * MCP 刷新失败时传空列表即可「下掉」整组工具，不会留下调用必然失败的幽灵工具。
     */
    fun replaceByPrefix(prefix: String, tools: List<Tool>) {
        synchronized(map) {
            map.keys.filter { it.startsWith(prefix) }.toList().forEach { map.remove(it) }
            tools.forEach { map[it.spec.name] = it }
        }
    }

    fun namesWithPrefix(prefix: String): List<String> =
        synchronized(map) { map.keys.filter { it.startsWith(prefix) } }

    fun riskOfPrefix(prefix: String): Risk = synchronized(map) {
        map.values.filter { it.spec.name.startsWith(prefix) }.map { it.spec.risk }.maxOrNull() ?: Risk.HIGH
    }

    fun riskOf(name: String): Risk = map[name]?.spec?.risk ?: Risk.HIGH

    /** 结合参数的动态风险，用于分级审批。 */
    fun effectiveRisk(name: String, argsJson: String): Risk {
        val tool = map[name] ?: return Risk.HIGH
        // 参数解析失败只影响风险分级（退化为 spec 声明风险），但必须留痕，否则审批级别被悄悄降级也无从发现
        val args = safe("tool.riskArgs:$name", JSONObject()) {
            if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        }
        return safe("tool.risk:$name", tool.spec.risk) { tool.riskFor(args) }
    }

    fun has(name: String): Boolean = map.containsKey(name)

    /** 按名称前缀分组，用于 UI 展示 */
    fun grouped(): Map<String, List<ToolSpec>> =
        map.values.groupBy { it.spec.name.substringBefore('_', it.spec.name) }
            .mapValues { e -> e.value.map { it.spec } }

    suspend fun execute(name: String, argsJson: String, callId: String, rt: ToolRuntime): ToolResult {
        val tool = map[name]
            ?: return ToolResult(
                callId, name, false,
                "错误：不存在名为「$name」的工具。可用工具：${map.keys.joinToString(", ")}"
            )
        val args = try {
            if (argsJson.isBlank()) JSONObject() else JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolResult(callId, name, false, "错误：工具参数不是合法 JSON（$argsJson）。请重新生成符合 schema 的参数。")
        }
        val out = try {
            tool.run(args, rt)
        } catch (e: ToolError) {
            return spill(callId, name, rt, false, "错误：${e.message}")
        } catch (e: Exception) {
            return spill(callId, name, rt, false, "错误：工具执行异常 ${e.javaClass.simpleName}: ${e.message}")
        }
        val ok = safe("tool.success:$name", true) { tool.successOf(out) }
        return spill(callId, name, rt, ok, out)
    }

    /**
     * 把超长输出落盘，只把「头 6 尾 4 + 落盘路径」交给模型。
     *
     * 之前只有 sh 工具有落盘（见 AndroidToolRuntime 的 Collector），其余工具照原样返回：
     * 一次 `ui_dump` 之类的万字符输出会直接进历史，之后每轮请求都要重发一遍，
     * 而且等到发送层 trimToolOutput 截断时，中段细节已经丢得没法回看 —— 想查也查不到。
     *
     * 现在统一在这里收口：超过阈值先落盘，落盘后再截断，模型随时能用 read 读回全文。
     * 阈值直接用发送层的 TOOL_OUTPUT_SOFT_LIMIT：全项目只有一个数，
     * 低于它的输出本来就不会被截断，落盘只是白占空间。
     */
    private suspend fun spill(
        callId: String,
        name: String,
        rt: ToolRuntime,
        ok: Boolean,
        text: String,
    ): ToolResult {
        if (text.length <= TOOL_OUTPUT_SOFT_LIMIT) return ToolResult(callId, name, ok, text)
        val path = withContext(Dispatchers.IO) {
            safeOrNull("tool.spill:$name") {
                val dir = java.io.File(rt.filesDir, "tool_out").apply { mkdirs() }
                val safeName = name.replace(Regex("[^A-Za-z0-9_]"), "_")
                val f = java.io.File(dir, "${System.currentTimeMillis()}_${safeName}_${callId.takeLast(6)}.txt")
                f.writeText(text)
                f.absolutePath
            }
        }
        if (path == null) {
            // 落盘失败也不能让模型拿到未截断的巨量文本，退回纯截断
            return ToolResult(callId, name, ok, trimToolOutput(text))
        }
        val notice = "\n…（完整输出共 ${text.length} 字符，已存到 $path；" +
            "需要细节请用 read 读这个文件，或把查询范围缩小）…"
        return ToolResult(
            callId = callId,
            name = name,
            ok = ok,
            output = trimToolOutput(text).trimEnd() + notice,
            spilledTo = path,
        )
    }
}
