package dev.jishu.agent.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 极简配置层。离线环境没有 DataStore，用手写 SharedPreferences 分面替代，
 * 这是 TaiXu「PreferenceFacades」思路的最小实现。
 *
 * 多模型：profiles 存 JSON 数组，active_profile 记当前选中项。
 * 老的单模型字段（base_url / api_key / model）保留为「当前档案的读写代理」，
 * 首次启动时若发现只有老字段没有 profiles，自动迁移成一条档案，不丢用户已填的密钥。
 */
class Prefs(ctx: Context) {

    /** 给同包的统计模块用的原始句柄（不含业务语义，只做读写）。 */
    internal val rawSp: SharedPreferences get() = sp

    companion object {
        /**
         * 定时任务列表是「整份 JSON 读-改-写」，而设置页和前台服务各自 new 一个 Prefs，
         * 所以锁必须是全局的，实例级锁挡不住另一边的覆盖。
         */
        private val LOCK = Any()
    }

    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("jishu", Context.MODE_PRIVATE)

    /**
     * 群聊消息单独一个 prefs 文件。
     *
     * SharedPreferences 的 apply() 会异步把「整个文件」重新序列化落盘，不是只写改动的那个 key。
     * 群聊每说一句话就要落一次盘（[AppState.speakOnce] 里每个角色各一次），如果和
     * jishu.xml 共用一份，那么每句发言都要重写整份设置——实测 jishu.xml 里
     * system_prompts(7.9KB) 等零碎配置加起来仍有数 KB，
     * 一次群聊 5 个角色就是 5 次全量重写，属于纯浪费。
     *
     * 拆出来后：群聊只碰自己那个小文件，设置页改配置也不会连带重写聊天记录。
     */
    private val groupSp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("jishu_group_msgs", Context.MODE_PRIVATE)

    /**
     * 角色卡 JSON 单独一个 prefs 文件。
     *
     * 理由同 [groupSp]：实测 characters_json 占 90962 字节，而整份 jishu.xml 才 94480 字节
     * （角色数据占 96%）。SharedPreferences 改任意一个键都要把整份文件重新序列化落盘，
     * 于是「改个思考等级」「切个主题」这种几十字节的改动也得写 94KB。
     *
     * 拆出来后设置文件回落到 3.5KB 量级，编辑角色也只碰自己这个文件。
     */
    private val charsSp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("jishu_chars", Context.MODE_PRIVATE)

    @Volatile
    private var charsMigrated = false

    /**
     * 把老版本留在 jishu.xml 里的 characters_json 搬到独立文件。
     *
     * 不能挂进 [migrateIfNeeded]：那个函数在「已有 profiles」时直接 return，
     * 已经配好模型的用户会永远搬不过来。
     *
     * 幂等且可中断：先写新文件再删旧键，中途被杀下次重搬；
     * 新文件已有值则只清旧键，绝不拿旧值覆盖新值。
     */
    private fun ensureCharsMigrated() {
        if (charsMigrated) return
        synchronized(LOCK) {
            if (charsMigrated) return
            charsMigrated = true
            if (charsSp.contains("characters_json")) {
                // 已经搬过，旧键是残留，清掉即可
                sp.edit().remove("characters_json").apply()
                return
            }
            val old = sp.getString("characters_json", "") ?: ""
            if (old.isBlank()) return
            charsSp.edit().putString("characters_json", old).apply()
            // 必须删旧键：留着的话 90KB 仍躺在 jishu.xml 里，
            // 等于只省了字符读写量、没省文件体积，每次落盘照样 94KB。
            sp.edit().remove("characters_json").apply()
        }
    }

    /* ---------------- 群聊消息（独立文件） ---------------- */

    fun groupMsg(key: String, def: String = ""): String = groupSp.getString(key, def) ?: def
    fun setGroupMsg(key: String, v: String) { groupSp.edit().putString(key, v).apply() }
    fun removeGroupMsg(key: String) { groupSp.edit().remove(key).apply() }

    @Volatile
    private var migrated = false

    /* ---------------- 模型档案 ---------------- */

    var profiles: List<ModelProfile>
        get() {
            migrateIfNeeded()
            return ModelProfile.listFromJson(sp.getString("profiles", "[]") ?: "[]")
        }
        set(v) = sp.edit().putString("profiles", ModelProfile.listToJson(v)).apply()

    var activeProfileId: String
        get() {
            migrateIfNeeded()
            return sp.getString("active_profile", "") ?: ""
        }
        set(v) = sp.edit().putString("active_profile", v).apply()

    /** 当前生效的模型档案；一个都没有时返回空白档案，避免各处判空。 */
    val activeProfile: ModelProfile
        get() {
            migrateIfNeeded()
            val list = ModelProfile.listFromJson(sp.getString("profiles", "[]") ?: "[]")
            val id = sp.getString("active_profile", "") ?: ""
            return list.firstOrNull { it.id == id } ?: list.firstOrNull() ?: ModelProfile()
        }

    fun selectProfile(id: String) {
        activeProfileId = id
    }

    /** 有则覆盖、无则追加；若当前没有选中项，顺手选中它。 */
    fun upsertProfile(p: ModelProfile) {
        val list = profiles.toMutableList()
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) list[i] = p else list.add(p)
        profiles = list
        if (activeProfileId.isBlank()) activeProfileId = p.id
    }

    fun deleteProfile(id: String) {
        val list = profiles.filterNot { it.id == id }
        profiles = list
        if (activeProfileId == id) activeProfileId = list.firstOrNull()?.id ?: ""
    }

    // 兼容旧调用点：读写都作用在当前档案上
    var baseUrl: String
        get() = activeProfile.baseUrl
        set(v) {
            val p = activeProfile
            upsertProfile(p.copy(baseUrl = v.trim()))
        }

    var apiKey: String
        get() = activeProfile.apiKey
        set(v) {
            val p = activeProfile
            upsertProfile(p.copy(apiKey = v.trim()))
        }

    var model: String
        get() = activeProfile.model
        set(v) {
            val p = activeProfile
            upsertProfile(p.copy(model = v.trim()))
        }

    /**
     * 思考等级：off / low / medium / high。
     *
     * 不放进档案里，是因为它更像「这一轮想问多深」的会话级偏好：
     * 同一个模型写代码时要 high、闲聊时要 off，来回切档案太麻烦。
     * 请求时由 OpenAiClient 翻译成各家的原生写法（见 thinkingPayload）。
     */
    var thinkingLevel: String
        get() = sp.getString("thinking_level", "off") ?: "off"
        set(v) = sp.edit().putString("thinking_level", v).apply()

    /* ---------------- MCP 服务器 ---------------- */

    var mcpServers: List<McpServerConfig>
        get() = McpServerConfig.listFromJson(sp.getString("mcp_servers_json", "[]") ?: "[]")
        set(v) = sp.edit().putString("mcp_servers_json", McpServerConfig.listToJson(v)).apply()

    fun upsertMcp(c: McpServerConfig) {
        val list = mcpServers.toMutableList()
        val i = list.indexOfFirst { it.id == c.id }
        if (i >= 0) list[i] = c else list.add(c)
        mcpServers = list
    }

    fun deleteMcp(id: String) {
        mcpServers = mcpServers.filterNot { it.id == id }
    }

    /* ---------------- 智能体 ---------------- */

    /** 额外 system prompt，用户可写入自己的风格约束（旧版单条，保留兼容） */
    var systemExtra: String
        get() = sp.getString("system_extra", "") ?: ""
        set(v) = sp.edit().putString("system_extra", v).apply()

    /**
     * 多条系统提示词预设，JSON 数组，元素形如 {"name":"..","content":"..","enabled":true}。
     * 全部启用的会在内置系统提示后拼接生效；为空时回退旧的单条 systemExtra（老用户无感迁移）。
     */
    var systemPrompts: String
        get() = sp.getString("system_prompts", "") ?: ""
        set(v) = sp.edit().putString("system_prompts", v).apply()

    /** 读取提示词预设列表；为空时把旧单条 systemExtra 迁移成一条，再没有就给默认几套 */
    fun promptItems(): List<PromptItem> {
        val raw = systemPrompts
        if (raw.isNotBlank()) return PromptItem.listFromJson(raw)
        val legacy = systemExtra.trim()
        return if (legacy.isNotEmpty()) listOf(PromptItem(name = "自定义", content = legacy))
        else PromptItem.defaults()
    }

    fun setPromptItems(list: List<PromptItem>) {
        systemPrompts = PromptItem.listToJson(list)
    }

    /** 构建环境在线下载地址（rootfs.bin）。留空则只能从内置包或外部文件安装。 */
    var rootfsUrl: String
        get() = sp.getString("rootfs_url", "") ?: ""
        set(v) = sp.edit().putString("rootfs_url", v.trim()).apply()

    /** 构建工具"已配好"手动标记：自动检测(软链/权限)误判时用户手动声明就绪，覆盖自动结果。 */
    var buildToolsManualOk: Boolean
        get() = sp.getBoolean("build_tools_manual_ok", false)
        set(v) = sp.edit().putBoolean("build_tools_manual_ok", v).apply()

    /** 当前选中的 Linux 环境 id(默认完整构建环境)。 */
    var selectedEnvId: String
        get() = sp.getString("selected_env_id", "build_full") ?: "build_full"
        set(v) = sp.edit().putString("selected_env_id", v).apply()

    /** 某个 Linux 环境的下载地址；build_full 兼容回退到旧 rootfsUrl。 */
    fun envUrl(id: String): String {
        val v = sp.getString("env_url_$id", "") ?: ""
        // 忽略旧的 jenkins.linuxcontainers.org 不完整源(缺 usr/bin/env/passwd)，回退代码默认
        if (v.isNotBlank() && !v.contains("jenkins.linuxcontainers.org")) return v
        if (id == "build_full") return rootfsUrl
        // 回退代码内置默认(LINUX_ENVS，debian_13 等已配 termux proot-distro 完整 rootfs)
        return dev.jishu.agent.ui.linuxEnvById(id).url
    }

    fun setEnvUrl(id: String, v: String) = sp.edit().putString("env_url_$id", v.trim()).apply()

    /** 某发行版选中的 apt 换源镜像 id(按 distro 名存，如 DEBIAN/UBUNTU/KALI)。 */
    fun aptMirrorId(distro: String): String = sp.getString("apt_mirror_$distro", "") ?: ""
    fun setAptMirrorId(distro: String, v: String) = sp.edit().putString("apt_mirror_$distro", v).apply()

    /**
     * 快捷指令列表。
     * 从未写过（key 不存在）时给一组内置默认值；用户主动清空后就是真的空，不再回填。
     */
    var quickCommands: List<QuickCommand>
        get() = if (!sp.contains("quick_cmds_json")) QuickCommand.defaults()
        else QuickCommand.listFromJson(sp.getString("quick_cmds_json", "[]") ?: "[]")
        set(v) = sp.edit().putString("quick_cmds_json", QuickCommand.listToJson(v)).apply()

    fun upsertQuickCommand(c: QuickCommand) {
        quickCommands = QuickCommand.upsertInto(quickCommands, c)
    }

    fun deleteQuickCommand(id: String) {
        quickCommands = quickCommands.filterNot { it.id == id }
    }

    /**
     * 自动批准等级：0=除只读外全部要批，1=自动批准 MEDIUM。
     * HIGH 永不受档位影响（旧版本存的 2 兼容按 1 处理）。
     */
    var autoApproveLevel: Int
        get() = sp.getInt("auto_approve", 0)
        set(v) = sp.edit().putInt("auto_approve", v).apply()

    /** 启动自愈：覆盖安装后系统会摘掉无障碍服务，启动时用 root 静默补写 */
    var autoHealA11y: Boolean
        get() = sp.getBoolean("auto_heal_a11y", true)
        set(v) = sp.edit().putBoolean("auto_heal_a11y", v).apply()

    /** 单步模式：每执行完一批工具就停下，等用户点「继续」 */
    var stepMode: Boolean
        get() = sp.getBoolean("step_mode", false)
        set(v) = sp.edit().putBoolean("step_mode", v).apply()

    /* ---------------- 主题（模块六·自由配色） ---------------- */

    /** 暗色模式 */
    var themeDark: Boolean
        get() = sp.getBoolean("theme_dark", false)
        set(v) = sp.edit().putBoolean("theme_dark", v).apply()

    /** 主色 ARGB（Int），默认 OPPO 绿 */
    var themeAccentArgb: Int
        get() = sp.getInt("theme_accent_argb", 0xFF00A870.toInt())
        set(v) = sp.edit().putInt("theme_accent_argb", v).apply()

    /** 圆角缩放（0.5~1.6） */
    var themeRadiusScale: Float
        get() = sp.getFloat("theme_radius_scale", 1f)
        set(v) = sp.edit().putFloat("theme_radius_scale", v.coerceIn(0.5f, 1.6f)).apply()

    /** 字号缩放（0.85~1.3），只缩放 sp 文字不动 dp */
    var themeFontScale: Float
        get() = sp.getFloat("theme_font_scale", 1f)
        set(v) = sp.edit().putFloat("theme_font_scale", v.coerceIn(0.85f, 1.3f)).apply()

    /** 正文行距缩放（0.9~1.5） */
    var themeLineHeightScale: Float
        get() = sp.getFloat("theme_line_height_scale", 1f)
        set(v) = sp.edit().putFloat("theme_line_height_scale", v.coerceIn(0.9f, 1.5f)).apply()

    /** 代码/工具输出字号缩放（0.8~1.5） */
    var themeCodeFontScale: Float
        get() = sp.getFloat("theme_code_font_scale", 1f)
        set(v) = sp.edit().putFloat("theme_code_font_scale", v.coerceIn(0.8f, 1.5f)).apply()

    /* ---------------- 角色卡（模块四） ---------------- */

    /**
     * 角色卡列表 JSON（独立 prefs 文件，理由见 [charsSp]）。
     *
     * getter 和 setter 都先确保迁移：若某个 setter 抢在首次读之前跑，
     * 新文件就会被写入新值，随后迁移判定「已搬过」而把旧角色卡整份丢弃。
     */
    var charactersJson: String
        get() {
            ensureCharsMigrated()
            return charsSp.getString("characters_json", "[]") ?: "[]"
        }
        set(v) {
            ensureCharsMigrated()
            charsSp.edit().putString("characters_json", v).apply()
        }

    /** 当前绑定的角色 id */
    var activeCharacterId: String
        get() = sp.getString("active_character", "") ?: ""
        set(v) = sp.edit().putString("active_character", v).apply()

    /** 我的人设（user persona）：角色对话时用作 user 的称呼与身份 */
    var persona: String
        get() = sp.getString("user_persona", "") ?: ""
        set(v) = sp.edit().putString("user_persona", v).apply()

    /** 是否在角色对话中启用人设 */
    var usePersona: Boolean
        get() = sp.getBoolean("use_persona", true)
        set(v) = sp.edit().putBoolean("use_persona", v).apply()

    /** 自动委派总开关：开启后主 Agent 可把子任务派发给"可委派"的专业角色(专家)执行。默认关。 */
    var autoDelegate: Boolean
        get() = sp.getBoolean("auto_delegate", false)
        set(v) = sp.edit().putBoolean("auto_delegate", v).apply()

    /** 预置专业角色库是否已灌入(只灌一次，用户删光也不重复灌) */
    var presetSeeded: Boolean
        get() = sp.getBoolean("preset_seeded", false)
        set(v) = sp.edit().putBoolean("preset_seeded", v).apply()

    /** 群聊分组 JSON（模块五） */
    var groupsJson: String
        get() = sp.getString("groups_json", "[]") ?: "[]"
        set(v) = sp.edit().putString("groups_json", v).apply()

    /** 通用 KV：群聊消息等按 id 分键的临时持久化走这里 */
    fun kv(key: String, def: String = ""): String = sp.getString(key, def) ?: def
    fun setKv(key: String, v: String) { sp.edit().putString(key, v).apply() }
    /** 删主 prefs 里的 key；群聊记录迁移到独立文件后用它清理旧 key。 */
    fun removeKv(key: String) { sp.edit().remove(key).apply() }

    /**
     * 单个任务最多跑多少轮工具。
     * 上限从 100 提到 200：编译/大规模改文件这类任务 100 轮经常不够，
     * 但默认仍是 24（多数任务十几轮就结束，调高默认只会白白多烧 token）。
     * setter 里也做一次范围收敛，避免别处直接赋值绕过界面校验写出离谱值。
     */
    var maxIterations: Int
        get() = sp.getInt("max_iter", 24)
        set(v) = sp.edit().putInt("max_iter", v.coerceIn(1, 200)).apply()

    var compactThreshold: Int
        get() = sp.getInt("compact_threshold", 60000)
        set(v) = sp.edit().putInt("compact_threshold", v).apply()

    /**
     * 模型上下文窗口（token）。用于发送前的预算兜底：估算接近上限就先压缩，
     * 而不是让端点回一个 400 context_length_exceeded。
     * 默认 32000。虽然主流国产模型给到 64k-128k，但 agent 循环每轮都重发全部历史，
     * 窗口开得越大、每轮 prefill 越久，首字延迟和费用都跟着涨。宁可早压缩，
     * 也不要让每一轮都背着 5 万 token 跑。需要长上下文时在设置里调高即可。
     */
    var contextLimit: Int
        get() = sp.getInt("context_limit", 32000)
        set(v) = sp.edit().putInt("context_limit", v.coerceIn(8000, 1_000_000)).apply()

    var shellTimeout: Int
        get() = sp.getInt("shell_timeout", 120)
        set(v) = sp.edit().putInt("shell_timeout", v).apply()

    /** 默认用 root 跑 shell（Agent 的 sh 工具与终端页共用） */
    var useRootByDefault: Boolean
        get() = sp.getBoolean("root_default", false)
        set(v) = sp.edit().putBoolean("root_default", v).apply()

    /** proot 容器前缀命令，例如 "proot-distro login ubuntu --" ；空表示不用 */
    var prootPrefix: String
        get() = sp.getString("proot_prefix", "") ?: ""
        set(v) = sp.edit().putString("proot_prefix", v.trim()).apply()

    /** 定时任务列表（JSON 存在 SharedPreferences 里，数量少，不需要建表） */
    var schedules: List<Schedule>
        get() = Schedule.listFromJson(sp.getString("schedules_json", "[]") ?: "[]")
        set(v) = sp.edit().putString("schedules_json", Schedule.listToJson(v)).apply()

    fun upsertSchedule(s: Schedule) = synchronized(LOCK) {
        val list = schedules.toMutableList()
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) list[i] = s else list.add(s)
        schedules = list
    }

    /**
     * 只更新 lastRun。
     * 后台执行完写回列表是「读-改-写」，若和设置页的编辑并发，用整份覆盖会把用户刚改的命令冲掉，
     * 所以这里单独提供方法并串行化。
     */
    fun markScheduleRun(id: String, at: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        schedules = schedules.map { if (it.id == id) it.copy(lastRun = at) else it }
    }

    fun deleteSchedule(id: String) = synchronized(LOCK) {
        schedules = schedules.filterNot { it.id == id }
    }

    /**
     * 永久放行清单：「工具名#风险级别」。
     * 用户在审批弹窗点「总是允许」后写入，之后同类操作不再弹窗。
     * 可以在设置里一键清空 —— 这比"自动全放行"安全，也比"每次都问"省事。
     */
    var alwaysAllow: Set<String>
        get() = sp.getStringSet("always_allow", emptySet()) ?: emptySet()
        private set(v) = sp.edit().putStringSet("always_allow", v).apply()

    fun addAlwaysAllow(key: String) {
        if (key.isBlank()) return
        alwaysAllow = alwaysAllow + key
    }

    fun clearAlwaysAllow() {
        sp.edit().remove("always_allow").apply()
    }

    fun isConfigured(): Boolean {
        val p = activeProfile
        return p.baseUrl.isNotBlank() && p.apiKey.isNotBlank() && p.model.isNotBlank()
    }

    /* ---------------- 迁移 ---------------- */

    /**
     * 老版本只有单模型字段（base_url / api_key / model）。
     * 这里把它们搬成一条档案，之后所有读写都走 profiles。
     */
    private fun migrateIfNeeded() {
        if (migrated) return
        migrated = true
        val raw = sp.getString("profiles", "") ?: ""
        if (raw.isNotBlank() && raw != "[]") return

        val oldBase = sp.getString("base_url", "") ?: ""
        val oldKey = sp.getString("api_key", "") ?: ""
        val oldModel = sp.getString("model", "") ?: ""
        if (oldBase.isBlank() && oldKey.isBlank() && oldModel.isBlank()) return

        val p = ModelProfile(
            name = when {
                oldModel.contains("deepseek") -> "DeepSeek"
                oldModel.isNotBlank() -> oldModel
                else -> "默认模型"
            },
            baseUrl = oldBase.ifBlank { "https://api.deepseek.com/v1" },
            apiKey = oldKey,
            model = oldModel.ifBlank { "deepseek-chat" },
            vision = false,
        )
        // 搬完必须删掉三个老字段：否则 api_key 明文会一直留在 jishu.xml 里，
        // 加密 profiles 等于白做（旧值仍在，随便一个备份就能读到 sk-xxx）。
        sp.edit()
            .putString("profiles", ModelProfile.listToJson(listOf(p)))
            .putString("active_profile", p.id)
            .remove("base_url")
            .remove("api_key")
            .remove("model")
            .apply()
    }

    /* ---------------- 最近使用 ---------------- */

    /**
     * 最近用过的模型档案 id，最新在前，最多 5 条。
     *
     * 模型多起来以后，选择列表按配置顺序排就等于每次都要在十几项里找同一个，
     * 所以把常用的提到顶部；它只是排序提示，不影响全局当前档案。
     */
    var recentProfileIds: List<String>
        get() = try {
            val a = org.json.JSONArray(sp.getString("recent_profiles", "[]") ?: "[]")
            (0 until a.length()).map { a.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
        private set(v) {
            sp.edit().putString("recent_profiles", org.json.JSONArray(v).toString()).apply()
        }

    fun touchRecentProfile(id: String) {
        if (id.isBlank()) return
        recentProfileIds = (listOf(id) + recentProfileIds.filterNot { it == id }).take(5)
    }

    /* ---------------- 一次性维护标记 ---------------- */

    /**
     * 历史 null 污染是否已做过全库清洗。
     *
     * 清洗是全表扫描 + 逐行比对，放在每次冷启动会白等；但不清又会让旧会话一直带着脏字。
     * 所以用标记位做成「一辈子只跑一次」，跑完置位。
     */
    var legacyScrubDone: Boolean
        get() = sp.getBoolean("legacy_scrub_done", false)
        set(v) = sp.edit().putBoolean("legacy_scrub_done", v).apply()

    /** 已提示过的崩溃日志文件名，避免同一份日志每次启动都弹一遍。 */
    var lastCrashSeen: String
        get() = sp.getString("last_crash_seen", "") ?: ""
        set(v) = sp.edit().putString("last_crash_seen", v).apply()

    /* ---------------- 项目绑定（git 分支隔离） ---------------- */

    /**
     * 绑定的项目主目录（容器内绝对路径，如 /root/JiShu）。空串 = 未绑定。
     * 它是 git 仓库根：主对话 = main = 它；项目对话从 main 切分支 + 复制工作副本。
     */
    var projectDir: String
        get() = sp.getString("project_dir", "/root/JiShu") ?: "/root/JiShu"
        set(v) = sp.edit().putString("project_dir", v).apply()

    /** 项目是否已 git init（冷启动只 ensure 一次；换绑项目时由设置页重置）。 */
    var projectGitInited: Boolean
        get() = sp.getBoolean("project_git_inited", false)
        set(v) = sp.edit().putBoolean("project_git_inited", v).apply()
    /** GitHub 远程辅总开关：默认关，用户显式开启才启用推送/PR 能力。 */
    var gitEnabled: Boolean
        get() = sp.getBoolean("git_enabled", false)
        set(value) { sp.edit().putBoolean("git_enabled", value).apply() }

    /* ---------------- 多 Agent 团队（CodeForge 移植） ----------------
     * 一个项目内多个子 Agent 在独立 git 分支 + worktree 并行干活。
     * 模型分三档按任务类型自动分配；档位留空 = 回退主对话当前模型。 */

    /** 强模型档案 id：写代码 / 重构 / 修 bug 类任务。空=主对话当前模型。 */
    var teamModelStrong: String
        get() = sp.getString("team_model_strong", "") ?: ""
        set(value) { sp.edit().putString("team_model_strong", value).apply() }

    /** 中档模型档案 id：测试 / 调研 / 分析类任务。空=回退强模型档，再空回退当前模型。 */
    var teamModelMedium: String
        get() = sp.getString("team_model_medium", "") ?: ""
        set(value) { sp.edit().putString("team_model_medium", value).apply() }

    /** 轻量模型档案 id：文档 / 翻译 / 整理类任务。空=回退中档档，再空回退当前模型。 */
    var teamModelLight: String
        get() = sp.getString("team_model_light", "") ?: ""
        set(value) { sp.edit().putString("team_model_light", value).apply() }

    /** 全局总并行度：所有项目、所有批次共享的并发子 Agent 上限（会员 15，默认 4）。 */
    var teamMaxParallel: Int
        get() = sp.getInt("team_max_parallel", 4).coerceIn(1, 15)
        set(value) { sp.edit().putInt("team_max_parallel", value.coerceIn(1, 15)).apply() }

    /** 每项目最大分支数：派遣前额度检查上限，超额先自动无损清理，仍超额弹清单由用户勾选删。 */
    var teamMaxBranches: Int
        get() = sp.getInt("team_max_branches", 6).coerceIn(2, 20)
        set(value) { sp.edit().putInt("team_max_branches", value.coerceIn(2, 20)).apply() }

    /** 单任务最大回退（重试）次数：子 Agent 失败后自动重试的上限，默认 2。 */
    var teamMaxRetries: Int
        get() = sp.getInt("team_max_retries", 2).coerceIn(0, 5)
        set(value) { sp.edit().putInt("team_max_retries", value.coerceIn(0, 5)).apply() }

    var githubEnabled: Boolean
        get() = sp.getBoolean("github_enabled", false)
        set(v) = sp.edit().putBoolean("github_enabled", v).apply()

    // ==================== 专家监督（三层） ====================
    /** 第一层规则监督总开关：默认关。开启后 AgentEngine 工具循环跑规则监督器，识别跑偏并干预。 */
    var superviseEnabled: Boolean
        get() = sp.getBoolean("supervise_enabled", false)
        set(v) = sp.edit().putBoolean("supervise_enabled", v).apply()

    /** 死磕阈值：同一工具+关键参数连续失败这么多次 → 暂停问用户。默认 3。 */
    var superviseStuckLimit: Int
        get() = sp.getInt("supervise_stuck_limit", 3)
        set(v) = sp.edit().putInt("supervise_stuck_limit", v.coerceIn(2, 10)).apply()

    /** 不更新进度阈值：连续这么多次工具调用没碰 task/note → 软提醒对照目标。默认 6。 */
    var superviseNoProgressLimit: Int
        get() = sp.getInt("supervise_noprogress_limit", 6)
        set(v) = sp.edit().putInt("supervise_noprogress_limit", v.coerceIn(3, 20)).apply()

    /** 构建连败阈值：build_apk 连续失败这么多次 → 暂停，别原样重试。默认 2。 */
    var superviseBuildFailLimit: Int
        get() = sp.getInt("supervise_buildfail_limit", 2)
        set(v) = sp.edit().putInt("supervise_buildfail_limit", v.coerceIn(1, 5)).apply()

    /** 上下文预警占比：估算 token 达上限的这个比例 → 提醒先落 note。默认 0.85。 */
    var superviseContextWarnRatio: Float
        get() = sp.getFloat("supervise_context_warn_ratio", 0.85f)
        set(v) = sp.edit().putFloat("supervise_context_warn_ratio", v.coerceIn(0.5f, 0.95f)).apply()

    // ---- 第二层：按需专家精判（默认关）。规则监督发现「疑似语义跑偏」时才调一次专家模型精细判断，
    // 避免规则误伤。专家档案留空表示跟随当前全局模型。
    var superviseExpertEnabled: Boolean
        get() = sp.getBoolean("supervise_expert_enabled", false)
        set(v) = sp.edit().putBoolean("supervise_expert_enabled", v).apply()

    /** 专家档案 id；空字符串 = 用全局当前 activeProfile。 */
    var superviseExpertProfileId: String
        get() = sp.getString("supervise_expert_profile_id", "") ?: ""
        set(v) = sp.edit().putString("supervise_expert_profile_id", v).apply()

    /** GitHub token 安全存储（独立 600 文件，不进 SP/日志/会话历史）。 */
    val githubStore by lazy { GitHubStore(ctx.applicationContext.filesDir) }
}
