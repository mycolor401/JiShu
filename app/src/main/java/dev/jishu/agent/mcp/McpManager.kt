package dev.jishu.agent.mcp

import dev.jishu.agent.core.McpServerConfig
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.tools.Tool
import dev.jishu.agent.tools.ToolError
import dev.jishu.agent.tools.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** 一个 MCP 服务器的连通状态，设置页直接拿来渲染绿/红点。 */
data class McpStatus(
    val id: String,
    val name: String,
    val ok: Boolean,
    val toolCount: Int,
    val message: String,
)

/**
 * 把一个远端 MCP 工具包装成本地 Tool。
 *
 * 名字加上服务器前缀（`mcp_<slug>_<tool>`）是为了避免两个服务器撞名，
 * 也方便刷新时按前缀整组替换。
 */
class McpTool(
    private val cfg: McpServerConfig,
    private val client: McpClient,
    private val def: McpToolDef,
) : Tool {

    override val spec: ToolSpec = ToolSpec(
        name = toolName(cfg, def.name),
        description = "[MCP·${cfg.name}] " + def.description.ifBlank { def.name },
        schema = def.schema,
        // 默认写操作按 HIGH（复审补遗 9）；只读名在 riskFor 里回 MEDIUM（操作者口径）
        risk = Risk.HIGH,
    )

    /**
     * 按读写分层（操作者口径）：只读类查询（list/get/search/read/…）回 MEDIUM，
     * 折中档免弹；create/add/update/delete/merge/push/fork 这类写操作仍 HIGH。
     */
    override fun riskFor(args: JSONObject): Risk =
        if (isReadOnlyName(def.name)) Risk.MEDIUM else Risk.HIGH

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        try {
            client.callTool(def.name, args)
        } catch (e: McpException) {
            throw ToolError("MCP「${cfg.name}」调用失败：${e.message}")
        }
    }

    companion object {
        /** 只读动词：名字里任何一段命中即只读（list_issues / get_file_contents / issue_read …） */
        private val READ_ONLY_TOKENS = setOf(
            "list", "get", "search", "read", "query", "show", "find",
            "fetch", "info", "status", "view", "describe", "lookup",
        )

        fun isReadOnlyName(raw: String): Boolean =
            raw.lowercase().split('_', '-', ' ').any { it in READ_ONLY_TOKENS }

        fun prefixOf(cfg: McpServerConfig): String = "mcp_${cfg.slug()}_"

        fun toolName(cfg: McpServerConfig, raw: String): String {
            val clean = raw.map { if (it.isLetterOrDigit() || it == '_' || it == '-') it else '_' }
                .joinToString("")
            return (prefixOf(cfg) + clean).take(64)
        }
    }
}

/**
 * MCP 管理器：按配置并发建连、发现工具、灌进 ToolRegistry。
 *
 * 刷新策略是「全量对齐」：连上的服务器整组替换工具，连不上的整组摘掉。
 * 这样界面上看到的工具列表永远等于真实可用的工具，不会出现调了必失败的幽灵工具。
 */
class McpManager(private val prefs: Prefs) {

    private val clients = ConcurrentHashMap<String, McpClient>()

    @Volatile
    var statuses: List<McpStatus> = emptyList()
        private set

    @Volatile
    var toolCount: Int = 0
        private set

    val enabledServerCount: Int get() = prefs.mcpServers.count { it.enabled && it.url.isNotBlank() }

    /** 每个服务器单独刷新，结果汇总；不抛异常，失败写进 status。 */
    suspend fun refreshAll(registry: ToolRegistry): List<McpStatus> = withContext(Dispatchers.IO) {
        val cfgs = prefs.mcpServers
        val result = mutableListOf<McpStatus>()

        for (cfg in cfgs) {
            val prefix = McpTool.prefixOf(cfg)
            when {
                !cfg.enabled -> {
                    registry.replaceByPrefix(prefix, emptyList())
                    result += McpStatus(cfg.id, cfg.name, false, 0, "已停用")
                }
                cfg.url.isBlank() -> {
                    registry.replaceByPrefix(prefix, emptyList())
                    result += McpStatus(cfg.id, cfg.name, false, 0, "未填地址")
                }
                else -> {
                    val client = clients.getOrPut(cfg.id) { McpClient(cfg) }
                    try {
                        val defs = client.listTools()
                        registry.replaceByPrefix(prefix, defs.map { McpTool(cfg, client, it) })
                        val label = if (client.displayName.isNotBlank()) client.displayName else cfg.name
                        result += McpStatus(cfg.id, cfg.name, true, defs.size, "$label · ${defs.size} 个工具")
                    } catch (e: Exception) {
                        clients.remove(cfg.id)
                        registry.replaceByPrefix(prefix, emptyList())
                        result += McpStatus(cfg.id, cfg.name, false, 0, humanize(e))
                    }
                }
            }
        }

        statuses = result
        toolCount = result.filter { it.ok }.sumOf { it.toolCount }
        result
    }

    /** 配置变了：丢掉旧连接，下次刷新重建 */
    fun invalidate(id: String? = null) {
        if (id == null) clients.clear() else clients.remove(id)
    }

    /** 启用项清空时把工具一起摘掉（不联网） */
    fun detachAll(registry: ToolRegistry) {
        clients.clear()
        prefs.mcpServers.forEach { cfg ->
            registry.replaceByPrefix(McpTool.prefixOf(cfg), emptyList())
        }
        statuses = emptyList()
        toolCount = 0
    }

    private fun humanize(e: Exception): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            m.contains("Failed to connect") || m.contains("timeout", true) -> "连接超时"
            m.contains("Unable to resolve host") -> "域名解析失败"
            else -> m.take(120)
        }
    }
}
