package dev.jishu.agent.core

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 极简配置层。离线环境没有 DataStore，用手写 SharedPreferences 分面替代，
 * 这是 TaiXu「PreferenceFacades」思路的最小实现。
 *
 * 多模型：profiles 存 JSON 数组，active_profile 记当前选中项。
 * 老的单模型字段（base_url / api_key / model）保留为「当前档案的读写代理」，
 * 首次启动时若发现只有老字段没有 profiles，自动迁移成一条档案，不丢用户已填的密钥。
 */
/**
 * @param ctx 必须是属性而不是裸构造参数：`diagnoseWriteFailure` 等方法体里要用它拼
 *   shared_prefs 路径。属性初始化器（如 githubStore 的 lazy）能捕获构造参数，
 *   普通方法体捕获不到——写成裸参数会编译报 Unresolved reference。
 *   本类对外从不暴露 ctx，故 private。
 */
class Prefs(private val ctx: Context) {

    /** 给同包的统计模块用的原始句柄（不含业务语义，只做读写）。 */
    internal val rawSp: SharedPreferences get() = sp

    /** 当前是否有可用的、已验证可上网的网络：断线重试时给用户一句准确提示。 */
    fun isOnline(): Boolean {
        val cm = ctx.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * 配置能否真正落盘的自检。
     *
     * 为什么必须有：SharedPreferences 的 apply() 返回 void，写入失败它只在 logcat 打一行
     * `E SharedPreferencesImpl: Couldn't rename file ...`，App 侧完全感知不到。
     * 实测踩过：jishu.xml 被外部进程改成 SELinux `unlabeled` 标签后，App 无权重命名/写入，
     * 于是**所有设置改完都静默丢失**——界面显示正常、重启就还原，持续了十二小时没人发现，
     * 用户以为是「模型配置被重置」的机枢 bug。
     *
     * 判定不能只看 commit() 返回值：rename 失败时它可能仍返回成功。
     * 这里用「写探针 → 读回磁盘文件确认」：磁盘内容里看不到探针，就说明内存写了、盘上没落。
     *
     * @return null = 正常；非 null = 给用户看的原因
     */
    fun diagnoseWriteFailure(): String? {
        val probeKey = "__jishu_write_probe"
        val stamp = System.currentTimeMillis().toString()
        return runCatching {
            // 1) commit 是同步落盘，比 apply 更能反映真实结果
            val committed = sp.edit().putString(probeKey, stamp).commit()
            if (!committed) return "配置文件写入被拒绝（commit 失败）"

            // 2) 读回磁盘上的真实内容：内存缓存会让 getString 读到值，必须看文件
            val dir = java.io.File(ctx.applicationInfo.dataDir, "shared_prefs")
            val f = java.io.File(dir, "jishu.xml")
            val onDisk = runCatching { f.readText() }.getOrNull()
            // 3) 清理探针，别把它留在用户配置里
            sp.edit().remove(probeKey).commit()

            when {
                onDisk == null -> "配置文件读不出来：${f.absolutePath}"
                !onDisk.contains(probeKey) ->
                    "配置写不进磁盘（改动会在重启后丢失）。常见原因是本应用数据目录的" +
                        "文件权限/SELinux 标签异常，可用 root 执行：restorecon -R ${dir.absolutePath}"
                else -> null
            }
        }.getOrElse { "配置自检异常：${it.message ?: it.javaClass.simpleName}" }
    }

    companion object {
        /**
         * 定时任务列表是「整份 JSON 读-改-写」，而设置页和前台服务各自 new 一个 Prefs，
         * 所以锁必须是全局的，实例级锁挡不住另一边的覆盖。
         */
        private val LOCK = Any()

        /**
         * 模型档案的内存缓存（跨实例共享，理由见 [profiles] getter 的注释）。
         *
         * 为什么必须有：getter 原先每次都走 JSON 解析，而 fromJson 里每个档案的 apiKey
         * 都要过 SecretStore.open（Keystore AES-GCM 解密，Cipher.getInstance 每次新建）。
         * 读它的地方偏偏很热：ChatHeader 每秒因 clockTick 重组一次 → showBalance →
         * balanceSupported() → effectiveProfile() → profiles。等于主线程上每秒一次 Keystore 解密，
         * 一次几到十几毫秒——这是「对话页不流畅」最大的单一来源。
         *
         * 失效策略：所有写入点（setter、老字段迁移）写完同步置空，下次读重新解析。
         * 写入频率极低（用户在设置页改档案），读取频率极高，缓存全是净赚。
         *
         * 不用 OnSharedPreferencesChangedListener：它是主线程异步投递，写完立刻读会读到旧缓存，
         * 不如在写入点同步失效来得确定。返回的 List 当只读用；要改走 upsertProfile / deleteProfile，
         * 它们内部都是 toMutableList / filterNot 出新列表再整体 set，不会就地改缓存对象。
         */
        @Volatile
        private var profilesCache: List<ModelProfile>? = null

        /**
         * 阅读位置最多记多少个会话。
         *
         * 一个会话记的是「索引 + 偏移」两个整数，40 条约 1.5KB，写进 jishu.xml 不心疼；
         * 再多的会话用户基本不会再翻回原位置，留着只是让这份 JSON 无限长。
         */
        private const val MAX_SCROLL_MEMO = 40
    }

    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("jishu", Context.MODE_PRIVATE)

    /**
     * 角色卡 JSON 单独一个 prefs 文件。
     *
     * 理由：实测 characters_json 占 90962 字节，而整份 jishu.xml 才 94480 字节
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

    @Volatile
    private var migrated = false

    /** 压缩阈值语义迁移是否已跑过（一辈子一次，见 [ensureCompactThresholdMigrated]）。 */
    @Volatile
    private var compactThrMigrated = false

    /**
     * 把旧版本写入的「手填压缩阈值」一次性清成自动（0）。
     *
     * 为什么必须清：旧版本的 compact_threshold 是个全局手填数，而设置页每次点保存都会
     * 把它写成一个具体值（哪怕用户本意是自动）。升级到「窗口跟着模型走」之后，
     * 这个历史值会一直压着自动推导——日志里表现为 `thr=54400(set=54400)`，
     * 而 budget 已经是 `窗口*85%`，两者口径分裂，且换模型时阈值纹丝不动。
     *
     * 清掉的行为等价性：0 = 自动取当前窗口的 85%，对当前模型的效果不比旧值差，
     * 而切模型后能真正跟着变。跑完置位，用户以后在设置页手填的值不会再被清掉。
     */
    private fun ensureCompactThresholdMigrated() {
        if (compactThrMigrated) return
        compactThrMigrated = true
        if (sp.getBoolean("compact_thr_auto_migrated", false)) return
        sp.edit()
            .putInt("compact_threshold", 0)
            .putBoolean("compact_thr_auto_migrated", true)
            .apply()
    }

    /* ---------------- 模型档案 ---------------- */

    /*
     * 缓存必须放在 companion（全局），不能是实例字段。
     *
     * 实测本项目有多个 Prefs 实例：AppState 一个，设置页 remember(ctx) 另建一个
     * （SettingsScreen.kt:2007），RunnerService / ScheduleReceiver / EnvTool 各自还有。
     * 而它们背后是同一份 jishu.xml（GetSharedPreferences 同名返回同实例）。
     * 如果缓存挂在实例上：设置页 upsertProfile 只清它自己的缓存，AppState 那份仍留着旧列表 →
     * 表现为「设置页改了模型，对话页还在用旧的」，要杀进程才恢复。
     * 与同文件里 LOCK 的理由完全一致：跨实例共享的东西就必须全局。
     */
    @Volatile
    private var deepSeekMigrated = false

    /**
     * DeepSeek 旧模型名一次性迁移：deepseek-chat / deepseek-reasoner 已退役，
     * 已有档案里存着它们升级后照样报错。只动官方地址 + 精确旧名的档案，
     * 中转站同名模型不受影响。跑完置位，用户以后手填什么都不再改。
     */
    private fun ensureDeepSeekModelMigrated() {
        if (deepSeekMigrated) return
        deepSeekMigrated = true
        if (sp.getBoolean("deepseek_flash_migrated", false)) return
        val raw = sp.getString("profiles", "") ?: ""
        if (raw.isNotBlank() && raw != "[]") {
            val retired = setOf("deepseek-chat", "deepseek-reasoner")
            val list = ModelProfile.listFromJson(raw)
            val fixed = list.map { prof ->
                if (!prof.baseUrl.contains("api.deepseek.com")) prof
                else prof.copy(
                    model = if (prof.model in retired) "deepseek-flash" else prof.model,
                    models = prof.models.map {
                        if (it in retired) "deepseek-flash" else it
                    }.distinct(),
                )
            }
            if (fixed != list) {
                sp.edit().putString("profiles", ModelProfile.listToJson(fixed)).apply()
                profilesCache = null
            }
        }
        sp.edit().putBoolean("deepseek_flash_migrated", true).apply()
    }

    var profiles: List<ModelProfile>
        get() {
            migrateIfNeeded()
            ensureDeepSeekModelMigrated()
            profilesCache?.let { return it }
            val list = ModelProfile.listFromJson(sp.getString("profiles", "[]") ?: "[]")
            profilesCache = list
            return list
        }
        set(v) {
            sp.edit().putString("profiles", ModelProfile.listToJson(v)).apply()
            profilesCache = null
        }

    var activeProfileId: String
        get() {
            migrateIfNeeded()
            return sp.getString("active_profile", "") ?: ""
        }
        set(v) = sp.edit().putString("active_profile", v).apply()

    /** 当前生效的模型档案；一个都没有时返回空白档案，避免各处判空。 */
    val activeProfile: ModelProfile
        get() {
            // 走带缓存的 profiles，不再自己解析一遍 JSON
            val list = profiles
            val id = activeProfileId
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
        // 指向被删档案的备用引用一并清掉，否则编辑页会显示一个不存在的备用名、
        // 故障转移时又静默不切，用户以为配了保险其实没有
        val list = profiles.filterNot { it.id == id }.map {
            if (it.fallbackProfileId == id) it.copy(fallbackProfileId = "") else it
        }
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
     * 思考等级：off / low / medium / high / xhigh / max。
     *
     * 不放进档案里，是因为它更像「这一轮想问多深」的会话级偏好：
     * 同一个模型写代码时要 high、闲聊时要 off，来回切档案太麻烦。
     * 请求时由 OpenAiClient 翻译成各家的原生写法（见 [Thinking]）。
     */
    var thinkingLevel: String
        get() = sp.getString("thinking_level", "off") ?: "off"
        set(v) = sp.edit().putString("thinking_level", v).apply()

    /* ---------------- Sign in with ChatGPT ---------------- */

    /** 本机 host id（urn:uuid:…），首次登录前生成并恒定，见 ChatGptAuth.hostId。 */
    var chatGptHostId: String
        get() = sp.getString("chatgpt_host_id", "") ?: ""
        set(v) = sp.edit().putString("chatgpt_host_id", v).apply()

    /**
     * 全部 ChatGPT 账号记录的密文（SecretStore 加密的 JSON 数组，含 token）。
     * 只允许 ChatGptAuth 读写；备份导出绝不包含这个键。
     */
    var chatGptAccountsSealed: String
        get() = sp.getString("chatgpt_accounts", "") ?: ""
        set(v) {
            // commit 同步落盘：refresh token 每次刷新都轮换，apply 的异步写若赶上进程被杀，
            // 盘上留的是已作废的旧 token，下次刷新直接 invalid_grant 把会话弄死。
            sp.edit().putString("chatgpt_accounts", v).commit()
        }

    /** 首次登录成功后的「正在使用 ChatGPT 套餐」说明只弹一次（官方 UI 指南）。 */
    var chatGptWelcomeShown: Boolean
        get() = sp.getBoolean("chatgpt_welcome_shown", false)
        set(v) = sp.edit().putBoolean("chatgpt_welcome_shown", v).apply()

    /**
     * 历史上因为思考参数被 400 拒绝过的档案指纹（见 [Thinking.profileKey]）。
     *
     * 为什么要记：把 off 从「不发字段」改成「显式发 none」之后，不认这个字段的端点
     * 会回 400。虽然有「只摘思考字段重试」兜着，但每次请求都先撞一次 400 会白白
     * 多一个往返和一段延迟。记住之后这个档案直接不发，一次代价换永久安静。
     *
     * 注意：这个黑名单只用于「端点压根不认思考参数」这一种情况。
     * 「档位值非法」（端点只认到 high、我们发了 max）降一档就能继续，
     * 「关档不被允许」（MiniMax 强制开思考）另有单独的记录——
     * 这两类混在一起拉黑，就是「切回低档也没反应」的根源。
     */
    val thinkUnsupportedProfiles: Set<String>
        get() = sp.getStringSet("think_unsupported", emptySet()) ?: emptySet()

    fun markThinkUnsupported(key: String) {
        if (key.isBlank()) return
        val cur = thinkUnsupportedProfiles
        if (key in cur) return
        sp.edit().putStringSet("think_unsupported", cur + key).apply()
    }

    /**
     * 「关」档不被允许的档案指纹。
     *
     * 与 [thinkUnsupportedProfiles] 分开记，因为两种 400 的补救完全不同：
     *  - 不认思考参数 → 以后干脆不发思考字段；
     *  - 不许关闭（MiniMax 强制开思考）→ 思考照发，只是「关」这一档降成最低档。
     *
     * 混在一起记的后果：用户被拒一次后切回 low/medium 也再也发不出思考参数，
     * 界面显示档位已切换、请求体却毫无变化——「调档位毫无反应且无提示」。
     */
    val thinkOffUnsupportedProfiles: Set<String>
        get() = sp.getStringSet("think_off_unsupported", emptySet()) ?: emptySet()

    fun markThinkOffUnsupported(key: String) {
        if (key.isBlank()) return
        val cur = thinkOffUnsupportedProfiles
        if (key in cur) return
        sp.edit().putStringSet("think_off_unsupported", cur + key).apply()
    }

    /**
     * 不认 reasoning_content 回传的档案指纹。
     *
     * 带 tool_calls 的助手消息默认回传 reasoning_content（DeepSeek 思考模式的
     * 硬要求，不回传模型每轮工具后都要重新推理一遍）。个别严格校验请求体的
     * 中转会因此 400；被拒一次就记下来，这个档案之后直接不回传，
     * 与思考参数黑名单同一套「一次 400 换永久安静」。
     */
    val reasoningEchoUnsupportedProfiles: Set<String>
        get() = sp.getStringSet("reasoning_echo_unsupported", emptySet()) ?: emptySet()

    fun markReasoningEchoUnsupported(key: String) {
        if (key.isBlank()) return
        val cur = reasoningEchoUnsupportedProfiles
        if (key in cur) return
        sp.edit().putStringSet("reasoning_echo_unsupported", cur + key).apply()
    }

    /**
     * 不接受 temperature 字段的档案指纹（推理类模型常见）。
     *
     * 键里带上温度值（profileKey|温度）：用户改了温度值就重新试探一次，
     * 不会因为旧值被拒就把新值也永久吞掉。与思考黑名单同一套
     * 「一次 400 换永久安静」——工具循环每轮都先撞一遍 400 的代价
     * 是每轮多一个往返加一条重试提示。
     */
    val temperatureUnsupportedProfiles: Set<String>
        get() = sp.getStringSet("temperature_unsupported", emptySet()) ?: emptySet()

    fun markTemperatureUnsupported(key: String) {
        if (key.isBlank()) return
        val cur = temperatureUnsupportedProfiles
        if (key in cur) return
        sp.edit().putStringSet("temperature_unsupported", cur + key).apply()
    }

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

    /** 各会话的阅读位置，JSON：{"会话id":{"i":索引,"o":偏移}}。跨进程保留阅读位置用。 */
    var scrollPositionsJson: String
        get() = sp.getString("scroll_positions", "") ?: ""
        set(v) = sp.edit().putString("scroll_positions", v).apply()

    /**
     * 读某个会话的阅读位置：返回「列表项索引 to 项内偏移」，没有记录或 JSON 坏掉都返回 null。
     *
     * 索引指聊天列表分组后（MsgGroup 展开）的 item 序号，不是消息条数。
     * 之所以不存像素：字号、行距、图片高度一变像素就全错位，索引 + 项内偏移能自愈。
     * 也之所以只存索引：往会话尾部追加消息只会在后面加 item，前面序号不变。
     */
    fun scrollPosOf(sessionId: Long): Pair<Int, Int>? {
        if (sessionId <= 0L) return null
        val raw = scrollPositionsJson
        if (raw.isBlank()) return null
        return runCatching {
            val o = org.json.JSONObject(raw).optJSONObject(sessionId.toString()) ?: return null
            o.getInt("i") to o.getInt("o")
        }.getOrNull()
    }

    /**
     * 记下某个会话的阅读位置。
     *
     * 这是整份 JSON 的读-改-写，所以调用方必须节流（滚动停下、切会话、退到后台时写），
     * 不要在滚动回调里逐帧调——那会每帧重序列化一遍整份 xml。
     */
    fun putScrollPos(sessionId: Long, index: Int, offset: Int) {
        if (sessionId <= 0L || index < 0) return
        synchronized(LOCK) {
            val o = runCatching {
                org.json.JSONObject(scrollPositionsJson.ifBlank { "{}" })
            }.getOrElse { org.json.JSONObject() }
            val key = sessionId.toString()
            // 先删再放：JSONObject 底层是 LinkedHashMap，这样刚写过的会话排到末尾，
            // 超限时按插入顺序丢最老的，丢掉的确实是「最久没看」的那个。
            o.remove(key)
            o.put(key, org.json.JSONObject().put("i", index).put("o", offset))
            if (o.length() > MAX_SCROLL_MEMO) {
                val stale = o.keys().asSequence().toList()
                stale.take(o.length() - MAX_SCROLL_MEMO).forEach { o.remove(it) }
            }
            sp.edit().putString("scroll_positions", o.toString()).apply()
        }
    }

    /** 忘掉某个会话的阅读位置（删会话时调，避免这份 JSON 里堆死 id） */
    fun forgetScrollPos(sessionId: Long) {
        if (sessionId <= 0L) return
        synchronized(LOCK) {
            val o = runCatching { org.json.JSONObject(scrollPositionsJson.ifBlank { "{}" }) }
                .getOrNull() ?: return
            if (!o.has(sessionId.toString())) return
            o.remove(sessionId.toString())
            sp.edit().putString("scroll_positions", o.toString()).apply()
        }
    }

    /**
     * 最后打开的会话 id。
     *
     * 为什么需要：冷启动原来用 `latestSessionId()`（按 updated_at 取最新），
     * 但用户最后看的不一定是最新更新的那个——切到旧会话后回桌面、进程被系统回收、
     * 重开就会跳到别的会话，看起来像「强制回到某个会话」。
     * 这里记住用户真实停留的会话，启动时优先恢复它。
     */
    var lastSessionId: Long
        get() = sp.getLong("last_session_id", 0L)
        set(v) = sp.edit().putLong("last_session_id", v).apply()

    /**
     * 破甲模式（无限制模式）总开关。
     *
     * 独立于「提示词预设」：提示词列表是用户自己写的可编辑条目，
     * 而这是一条由代码保证内容、不可编辑的行为开关，语义不同。
     * 混在列表里会出现「用户改坏/删掉了却以为还开着」的问题。
     * 开启后由 AgentEngine 拼装系统提示时追加 Config.UNRESTRICTED_PROMPT。
     */
    var unrestrictedMode: Boolean
        get() = sp.getBoolean("unrestricted_mode", false)
        set(v) = sp.edit().putBoolean("unrestricted_mode", v).apply()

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

    /** 当前选中的 Linux 环境 id(默认 Debian 13 基础档)。 */
    var selectedEnvId: String
        get() = sp.getString("selected_env_id", "debian_13") ?: "debian_13"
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

    /**
     * 某环境包的「已核验过」指纹（TOFU：首次下载后记下）。
     *
     * 为什么需要：内置 5 个环境的 sha256 全是空串（上游 rootfs 会随版本更新，
     * 硬编值会让老用户在上游发新版当天集体下载失败）。于是完整校验从没跑过 ——
     * F-02 里那句「核对 sha256」只是代码里的一句话。
     * 这里补上首次信任：第一次下载记下指纹，以后每次都必须一致 ——
     * 中间人换包、镜像被改、地址填错都会被抓到；上游发了新版则由用户清掉该环境的复核值再下。
     */
    fun envSha(id: String): String = sp.getString("env_sha_$id", "") ?: ""
    fun setEnvSha(id: String, v: String) =
        sp.edit().putString("env_sha_$id", v.trim()).apply()

    /** 清掉某环境的已记指纹（上游发新版、用户想重下时用）。 */
    fun clearEnvSha(id: String) = sp.edit().remove("env_sha_$id").apply()

    /** 某发行版选中的 apt 换源镜像 id(按 distro 名存，如 DEBIAN/UBUNTU/KALI)。 */
    fun aptMirrorId(distro: String): String = sp.getString("apt_mirror_$distro", "") ?: ""
    fun setAptMirrorId(distro: String, v: String) = sp.edit().putString("apt_mirror_$distro", v).apply()

    /**
     * 快捷指令列表。
     * 从未写过（key 不存在）时给一组内置默认值；用户主动清空后就是真的空，不再回填。
     */
    var quickCommands: List<QuickCommand>
        get() {
            if (!sp.contains("quick_cmds_json")) return QuickCommand.defaults()
            val list = QuickCommand.listFromJson(sp.getString("quick_cmds_json", "[]") ?: "[]")
            // 老用户升级补齐：内置「深度研究」是后加的，只补一次（用户删掉后不会再塞回来）
            if (!sp.getBoolean("quick_deep_research_added", false)) {
                val dr = QuickCommand.deepResearch()
                val has = list.any { it.id == dr.id || it.label == dr.label }
                if (has) {
                    sp.edit().putBoolean("quick_deep_research_added", true).apply()
                } else {
                    val merged = list + dr
                    sp.edit()
                        .putString("quick_cmds_json", QuickCommand.listToJson(merged))
                        .putBoolean("quick_deep_research_added", true)
                        .apply()
                    return merged
                }
            }
            return list
        }
        set(v) {
            // 写列表同时置位补齐标记：新用户首次操作若就是删除「深度研究」，
            // 不置位的话下次读取会走迁移分支把它重新塞回来
            sp.edit()
                .putString("quick_cmds_json", QuickCommand.listToJson(v))
                .putBoolean("quick_deep_research_added", true)
                .apply()
        }

    fun upsertQuickCommand(c: QuickCommand) {
        quickCommands = QuickCommand.upsertInto(quickCommands, c)
    }

    /* ---------------- 常用功能收藏夹（右侧面板） ---------------- */

    /**
     * 右侧「常用功能」面板里的收藏夹：用户自己挑的有序列表。
     * 从没写过时给一组默认项（开箱即用）；用户主动清空后就是真的空，不再回填。
     */
    var favoriteFeatures: List<FavoriteFeature>
        get() {
            if (!sp.contains("fav_features_json")) return FavoriteFeature.defaults()
            val raw = FavoriteFeature.listFromJson(sp.getString("fav_features_json", "[]") ?: "[]")
            // 迁移：早期默认收藏里带过「压缩上下文」，后来按要求撤掉了（三点菜单里本来就有）。
            // 老设备存的还是那份 6 项，读出来顺手剔掉并落库，面板里才不会再冒出来。
            val cleaned = raw.filterNot { it.id == "compress" }
            if (cleaned.size != raw.size) {
                sp.edit().putString("fav_features_json", FavoriteFeature.listToJson(cleaned)).apply()
            }
            return cleaned
        }
        set(v) {
            sp.edit().putString("fav_features_json", FavoriteFeature.listToJson(v)).apply()
        }

    /** 加一项：已在收藏里就替换（保留原位置），否则追加到末尾。 */
    fun upsertFavoriteFeature(f: FavoriteFeature) {
        val list = favoriteFeatures.toMutableList()
        val i = list.indexOfFirst { it.id == f.id }
        if (i >= 0) list[i] = f else list.add(f)
        favoriteFeatures = list
    }

    fun removeFavoriteFeature(id: String) {
        favoriteFeatures = favoriteFeatures.filterNot { it.id == id }
    }

    /** 上下移动一项：delta = -1 上移，+1 下移。 */
    fun moveFavoriteFeature(id: String, delta: Int) {
        val list = favoriteFeatures.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val j = i + delta
        if (j !in list.indices) return
        val item = list.removeAt(i)
        list.add(j, item)
        favoriteFeatures = list
    }

    /* ---------------- 语音（P2）：语音输入与朗读 ---------------- */

    /** 语音识别引擎：auto（默认，优先内置离线）/ offline（内置离线）/ system / api */
    var voiceAsrEngine: String
        get() = sp.getString("voice_asr_engine", "auto") ?: "auto"
        set(v) = sp.edit().putString("voice_asr_engine", v).apply()

    /** API 转写复用的模型档案 id；空 = 跟随当前档案 */
    var voiceAsrProfileId: String
        get() = sp.getString("voice_asr_profile_id", "") ?: ""
        set(v) = sp.edit().putString("voice_asr_profile_id", v).apply()

    /** API 转写模型名（OpenAI 兼容端点通常为 whisper-1） */
    var voiceAsrModel: String
        get() = sp.getString("voice_asr_model", "whisper-1") ?: "whisper-1"
        set(v) = sp.edit().putString("voice_asr_model", v.trim()).apply()

    /** 整轮结束后是否自动朗读回复（默认关） */
    var voiceAutoSpeak: Boolean
        get() = sp.getBoolean("voice_auto_speak", false)
        set(v) = sp.edit().putBoolean("voice_auto_speak", v).apply()

    /** 语音识别语言（系统识别用完整 language tag；API 转写取前两位） */
    var voiceLanguage: String
        get() = sp.getString("voice_language", "zh-CN") ?: "zh-CN"
        set(v) = sp.edit().putString("voice_language", v).apply()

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

    /**
     * 对话正文字号缩放（0.8~1.6）：只放大/缩小聊天消息的正文，不动其它界面。
     *
     * 为什么不复用 theme_font_scale：那个经 LocalDensity 全局缩放所有 sp，
     * 连按钮、副标题、状态栏跟着一起变，想「正文舒服点、别的小字别变大」时有两难。
     */
    var themeChatFontScale: Float
        get() = sp.getFloat("theme_chat_font_scale", 1f)
        set(v) = sp.edit().putFloat("theme_chat_font_scale", v.coerceIn(0.8f, 1.6f)).apply()

    /** 玻璃高光强度（0~0.4） */
    var themeGlassAlpha: Float
        get() = sp.getFloat("theme_glass_alpha", 0.14f)
        set(v) = sp.edit().putFloat("theme_glass_alpha", v.coerceIn(0f, 0.4f)).apply()

    /** 用户保存的自定义主题（序列化字符串，空串=未保存） */
    var themeCustomPreset: String
        get() = sp.getString("theme_custom_preset", "") ?: ""
        set(v) = sp.edit().putString("theme_custom_preset", v).apply()

    /**
     * 明暗模式三档（light/dark/system）。null = 旧存档还没有这个键，
     * ThemeState 据此按旧 theme_dark 布尔迁移并回写，迁移只发生一次。
     */
    var themeModeRaw: String?
        get() = sp.getString("theme_mode", null)
        set(v) = sp.edit().putString("theme_mode", v).apply()

    /** 浅色主色。null = 旧存档，迁移时与深色槽一起填旧 theme_accent_argb。 */
    var themeAccentLightArgb: Int?
        get() = if (sp.contains("theme_accent_light_argb")) sp.getInt("theme_accent_light_argb", 0) else null
        set(v) {
            val e = sp.edit()
            if (v == null) e.remove("theme_accent_light_argb") else e.putInt("theme_accent_light_argb", v)
            e.apply()
        }

    /** 深色主色。null = 旧存档，迁移口径同浅色槽。 */
    var themeAccentDarkArgb: Int?
        get() = if (sp.contains("theme_accent_dark_argb")) sp.getInt("theme_accent_dark_argb", 0) else null
        set(v) {
            val e = sp.edit()
            if (v == null) e.remove("theme_accent_dark_argb") else e.putInt("theme_accent_dark_argb", v)
            e.apply()
        }

    /**
     * 「我的主题」多槽存档（encodeSavedThemes 格式）。
     * null = 还没迁移过旧单槽；空串 = 迁移过且槽已删空——两者必须分清，
     * 否则删光后下次启动会把旧单槽重新迁回来。
     */
    var themeSavedThemesRaw: String?
        get() = sp.getString("theme_saved_themes", null)
        set(v) = sp.edit().putString("theme_saved_themes", v).apply()

    /** 上次套用的预设名（空串=没套过/已改走存档主题），「已修改」提示靠它跨重启保留。 */
    var themeLastPreset: String
        get() = sp.getString("theme_last_preset", "") ?: ""
        set(v) = sp.edit().putString("theme_last_preset", v).apply()

    /**
     * 整套主题一次写入（单个 editor）：滑块拖动每 tick 都走这里，
     * 不能拆成十几个 edit().apply() 排队写盘。数值钳制与各单项 setter 同口径。
     * [legacyDark] 为 null 表示跟随系统、旧布尔键保持不动（降级兼容，见 ThemeState）。
     */
    fun saveThemeState(
        mode: String,
        accentLightArgb: Int,
        accentDarkArgb: Int,
        radiusScale: Float,
        fontScale: Float,
        lineHeightScale: Float,
        codeFontScale: Float,
        glassAlpha: Float,
        chatFontScale: Float,
        barGlassTop: Boolean,
        barGlassChat: Boolean,
        barGlassAlpha: Float,
        legacyDark: Boolean?,
        legacyAccentArgb: Int,
    ) {
        val e = sp.edit()
            .putString("theme_mode", mode)
            .putInt("theme_accent_light_argb", accentLightArgb)
            .putInt("theme_accent_dark_argb", accentDarkArgb)
            .putFloat("theme_radius_scale", radiusScale.coerceIn(0.5f, 1.6f))
            .putFloat("theme_font_scale", fontScale.coerceIn(0.85f, 1.3f))
            .putFloat("theme_line_height_scale", lineHeightScale.coerceIn(0.9f, 1.5f))
            .putFloat("theme_code_font_scale", codeFontScale.coerceIn(0.8f, 1.5f))
            .putFloat("theme_glass_alpha", glassAlpha.coerceIn(0f, 0.4f))
            .putFloat("theme_chat_font_scale", chatFontScale.coerceIn(0.8f, 1.6f))
            .putBoolean("glass_top_bar", barGlassTop)
            .putBoolean("glass_chat_bar", barGlassChat)
            .putFloat("glass_bar_alpha", clampGlassAlpha(barGlassAlpha))
            .putInt("theme_accent_argb", legacyAccentArgb)
        if (legacyDark != null) e.putBoolean("theme_dark", legacyDark)
        e.apply()
    }

    /**
     * 多槽存档写入用 commit 同步落盘：这是低频用户动作，同步写无感；
     * 若用 apply 异步写，用户删空槽后立刻杀进程，迁移哨兵可能没落盘、
     * 旧单槽下次启动被重新迁回——正是哨兵要防的事。
     */
    fun writeThemeSavedThemes(raw: String) {
        sp.edit().putString("theme_saved_themes", raw).commit()
    }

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

    /**
     * 记忆宫殿·自动沉淀：回合结束后自动提炼稳定事实入长期记忆。默认关——
     * 自动写记忆是「替用户做主」的动作，必须显式开启；角色会话与敏感内容永不自动记。
     */
    var autoMemoryExtract: Boolean
        get() = sp.getBoolean("auto_memory_extract", false)
        set(v) = sp.edit().putBoolean("auto_memory_extract", v).apply()

    /** 预置专业角色库是否已灌入(只灌一次，用户删光也不重复灌) */
    var presetSeeded: Boolean
        get() = sp.getBoolean("preset_seeded", false)
        set(v) = sp.edit().putBoolean("preset_seeded", v).apply()

    /** 通用 KV：按 key 的临时持久化走这里 */
    fun kv(key: String, def: String = ""): String = sp.getString(key, def) ?: def
    fun setKv(key: String, v: String) { sp.edit().putString(key, v).apply() }
    /** 删主 prefs 里的 key。 */
    fun removeKv(key: String) { sp.edit().remove(key).apply() }

    /**
     * 单个任务最多跑多少轮工具。
     * 上限 200 → 500：真正的长任务（大规模改文件、整机排查）200 轮仍会被截断，
     * 撞上限后只能手动点「继续」接着跑，体验很差。默认仍是 24（多数任务十几轮就结束，
     * 调高默认只会白白多烧 token）。
     * setter 里也做一次范围收敛，避免别处直接赋值绕过界面校验写出离谱值。
     */
    var maxIterations: Int
        get() {
            migrateMaxIterationsUp()
            return sp.getInt("max_iter", 24)
        }
        set(v) = sp.edit().putInt("max_iter", v.coerceIn(1, MAX_ITERATIONS_CAP)).apply()

    /**
     * 把「本来顶在旧上限 200」的用户抬到新上限 500。
     *
     * 为什么要在读的时候迁移一次：上限从 200 提到 500 对这类用户是空改动——
     * 他填 200 就是想跑满上限，上限抬了他却还停在 200，等于没生效。
     * 只做一次（置位后不再动），之后用户在设置页主动调到哪儿就是哪儿。
     */
    private fun migrateMaxIterationsUp() {
        if (maxIterMigrated) return
        maxIterMigrated = true
        if (sp.getBoolean("max_iter_cap_migrated", false)) return
        if (sp.getInt("max_iter", 24) == 200) {
            sp.edit().putInt("max_iter", MAX_ITERATIONS_CAP).apply()
        }
        sp.edit().putBoolean("max_iter_cap_migrated", true).apply()
    }

    @Volatile
    private var maxIterMigrated = false

    /**
     * 压缩触发阈值（token）。**0 = 自动**（取窗口的 85%）。
     *
     * 为什么改成自动：阈值和窗口是两个耦合的数，分开手填就会出现
     * 「窗口 1M 但阈值还是 6 万」这种白白丢历史，或「阈值比窗口还大」永不压缩。
     * 需要更早/更晚压缩的用户仍然可以填一个正数覆盖，但默认交给窗口推导。
     */
    var compactThreshold: Int
        get() {
            ensureCompactThresholdMigrated()
            val v = sp.getInt("compact_threshold", 0)
            if (v > 0) return v.coerceAtMost(contextLimit)
            // 自动档不再是「窗口 × 85%」：85% 是保命线，不是舒适线。
            // 标称 1M 的模型按 85% 算等于 85 万，实测上下文一路滚到 80 万都没触发过一次压缩，
            // 每轮请求越来越慢越来越贵。自动值改为窗口 50%，并叠加「实测水位」
            // （曾被端点以超窗 400 拒过的量级）再压低。
            val p = activeProfile
            return autoCompactThreshold(contextLimit, promptCeiling(Thinking.profileKey(p.baseUrl, p.model)))
        }
        set(v) = sp.edit().putInt("compact_threshold", if (v <= 0) 0 else v.coerceAtLeast(1_000)).apply()

    /**
     * 端点实测的 prompt 水位（token）：某次「上下文超窗」400 被确认时写入，只降不升。
     *
     * 为什么需要：档案里填的（或按模型名推断的）窗口可能虚高——标称 1M、实际 34 万就拒收。
     * 这条一手证据记下来之后，自动压缩阈值就能提前收到水位下面，不必每次任务都等一次 400。
     * 按 profile 指纹分开存，换模型互不影响。
     */
    fun promptCeiling(key: String): Int =
        if (key.isBlank()) 0 else sp.getInt("prompt_ceiling_" + key, 0)

    fun notePromptCeiling(key: String, tokens: Int) {
        if (key.isBlank() || tokens <= 0) return
        val cur = promptCeiling(key)
        // 只降不升：首次观测到的失败水位就是最可靠的上界，后来的成功可能只是历史变短了
        if (cur in 1..tokens) return
        sp.edit().putInt("prompt_ceiling_" + key, tokens).apply()
    }

    /**
     * 压缩预算（token）：和 [compactThreshold] 一套口径，取窗口 85% 与实测水位的较小者。
     *
     * planCompact 的 overBudget 分支会按它判定「已经顶到窗口」，所以它同样不能停在虚高的
     * 窗口 85% 上——否则真实上限只有 34 万的模型永远走不到 overBudget。
     */
    fun compactBudget(): Int {
        val window = contextLimit
        val p = activeProfile
        val ceiling = promptCeiling(Thinking.profileKey(p.baseUrl, p.model))
        val byWindow = (window.toLong() * 85 / 100).toInt()
        return if (ceiling > 0) minOf(byWindow, ceiling) else byWindow
    }

    /** 用户是否手填了阈值（界面用来区分「自动」与「自定义」）。 */
    val compactThresholdIsAuto: Boolean
        get() {
            ensureCompactThresholdMigrated()
            return sp.getInt("compact_threshold", 0) <= 0
        }

    /**
     * 模型上下文窗口（token）。**跟着当前模型档案走**，不再是一个全局手填数。
     *
     * 窗口是模型属性：切到 1M 窗口的模型就该用满，切到 32k 的小模型就该压早一点。
     * 以前只有一个全局输入框，切模型后忘了改就会两头出错——
     * 大模型白丢历史（按 32k 压缩），小模型请求顶爆拿 400。
     * 现在读 [ModelProfile.resolvedContextWindow]：档案里填了听档案，填 0 按模型名推断。
     * setter 仍然保留，写回当前档案的 contextWindow，旧调用点不用改。
     */
    var contextLimit: Int
        get() = activeProfile.resolvedContextWindow.coerceIn(8_000, 2_000_000)
        set(v) {
            val p = activeProfile
            upsertProfile(p.copy(contextWindow = v.coerceIn(0, 2_000_000)))
        }

    var shellTimeout: Int
        get() = sp.getInt("shell_timeout", 120)
        set(v) = sp.edit().putInt("shell_timeout", v).apply()

    /** 默认用 root 跑 shell（Agent 的 sh 工具与终端页共用） */
    var useRootByDefault: Boolean
        get() = sp.getBoolean("root_default", false)
        set(v) = sp.edit().putBoolean("root_default", v).apply()

    /**
     * 允许网络工具访问本机 / 局域网地址（默认关）。
     *
     * 关着的时候 `web_fetch` / `http_request` / `web_search` 拒绝 127.*、10.*、
     * 192.168.*、169.254.*、localhost、局域网短名等目标 —— 否则提示注入可以让模型
     * 去抓本机的 DevTools / adb / 路由器管理页，那些服务默认信任本机请求。
     * 自己确实要调本机接口时再打开。见 [UrlGuard]。
     */
    var allowLocalNet: Boolean
        get() = sp.getBoolean("allow_local_net", false)
        set(v) = sp.edit().putBoolean("allow_local_net", v).apply()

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

    /** 场景自动化规则（JSON 落 SharedPreferences，与 schedules 同一套取舍） */
    var autoRules: List<AutoRule>
        get() = AutoRule.listFromJson(sp.getString("auto_rules_json", "[]") ?: "[]")
        set(v) = sp.edit().putString("auto_rules_json", AutoRule.listToJson(v)).apply()

    fun upsertRule(r: AutoRule) = synchronized(LOCK) {
        val list = autoRules.toMutableList()
        val i = list.indexOfFirst { it.id == r.id }
        if (i >= 0) list[i] = r else list.add(r)
        autoRules = list
    }

    /** 只更新 lastRun（与 markScheduleRun 同理：避免整份覆盖冲掉并发编辑） */
    fun markRuleRun(id: String, at: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        autoRules = autoRules.map { if (it.id == id) it.copy(lastRun = at) else it }
    }

    fun deleteRule(id: String) = synchronized(LOCK) {
        autoRules = autoRules.filterNot { it.id == id }
    }

    /** 顶栏玻璃（二级页）：半透明顶栏+渐变带。默认开（1419 起的既有视觉）。 */
    var glassTopBar: Boolean
        get() = sp.getBoolean("glass_top_bar", true)
        set(v) = sp.edit().putBoolean("glass_top_bar", v).apply()

    /** 对话页顶栏玻璃：消息从顶栏下滚过。默认关（对话页首屏最贵，叠层布局单独开关）。 */
    var glassChatBar: Boolean
        get() = sp.getBoolean("glass_chat_bar", false)
        set(v) = sp.edit().putBoolean("glass_chat_bar", v).apply()

    /** 栏板玻璃不透明度（0.5~1.0，1=不透明）。二级页/对话页顶栏共用一个强度。 */
    var glassBarAlpha: Float
        get() = clampGlassAlpha(sp.getFloat("glass_bar_alpha", 0.88f))
        set(v) = sp.edit().putFloat("glass_bar_alpha", clampGlassAlpha(v)).apply()

    /** 每日简报：定时生成并推通知。默认关（主动推送必须显式开启）。 */
    var briefingEnabled: Boolean
        get() = sp.getBoolean("briefing_enabled", false)
        set(v) = sp.edit().putBoolean("briefing_enabled", v).apply()

    /** 每日简报的推送时刻（HH:mm） */
    var briefingTime: String
        get() = sp.getString("briefing_time", "08:00") ?: "08:00"
        set(v) = sp.edit().putString("briefing_time", v).apply()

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
        var next = alwaysAllow + key
        /*
         * 逐字命令（#full:）这一档要限个量。
         *
         * 它按命令原文哈希建 key —— 每授权一次新命令就多一条，没有任何去重。
         * 1432~1434 期间因为 ShellTool 把 root 一律判 HIGH，每条命令都弹窗、
         * 每条授权都单独占一行，「已授权」列表实测涨到 17 条以上还在涨（截图），
         * 用户的原话是「这个记录不得撑爆」。
         *
         * 除了把误判的风险分级改对（见 ShellTool.riskFor），这里再加一道硬上限：
         * full: 类条目最多留 MAX_FULL 条，超了丢最早的非当前条目 —— 丢了只是要重新点一次，
         * 不会放宽任何权限。
         */
        val fulls = next.filter { it.contains("#full:") }
        if (fulls.size > MAX_FULL_GRANTS) {
            val keep = fulls.toList().takeLast(MAX_FULL_GRANTS).toSet() + key
            next = next.filter { !it.contains("#full:") || it in keep }.toSet()
        }
        alwaysAllow = next
    }

    /** 逐字命令授权的上限（超出丢最旧的，只是要重新确认一次）。 */
    private val MAX_FULL_GRANTS = 40

    /** 删掉单条授权（设置页「已授权」列表逐行可删）。 */
    fun removeAlwaysAllow(key: String) {
        if (key.isBlank()) return
        alwaysAllow = alwaysAllow - key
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
            model = oldModel.ifBlank { "deepseek-flash" },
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
        // 这里绕过了 setter 直写 sp：不手动失效的话，首次迁移那一轮读到的是空缓存
        profilesCache = null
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

    /**
     * 已经看过更新公告的版本号（旧字段，保留仅为了兼容存量数据）。
     *
     * ⚠️ 不要再拿它做「该不该弹公告」的判定：versionName 长期停在 1.2.8，
     * 看过一次之后这里就永远是 1.2.8，后面每个新包都不弹了。
     * 判定改用 [lastSeenCode]（versionCode，每次出包自增）。
     */
    var lastSeenVersion: String
        get() = sp.getString("last_seen_version", "") ?: ""
        set(v) = sp.edit().putString("last_seen_version", v).apply()

    /**
     * 已经看过更新公告的构建号（versionCode）。
     *
     * 每次都自增，所以「当前 code > 上次看过的 code」天然等价于「这是个新包」。
     * 0 表示从没看过（全新安装或升级自旧版），此时新包会弹一次公告。
     */
    var lastSeenCode: Int
        get() = sp.getInt("last_seen_code", 0)
        set(v) = sp.edit().putInt("last_seen_code", v).apply()

    /**
     * 启动后自动检查更新（默认开，「关于」页可关）。
     *
     * 只在冷启动延迟几秒后静默查一次、最多 6 小时一次（见
     * [Updater.shouldAutoCheck]），没有后台常驻、没有定时唤醒；
     * 关掉后「关于」页的手动「在线更新」照旧可用。
     */
    var autoUpdateCheck: Boolean
        get() = sp.getBoolean("auto_update_check", true)
        set(v) = sp.edit().putBoolean("auto_update_check", v).apply()

    /**
     * 上次自动检查更新的时刻（毫秒，0 = 从没自动查过）。
     *
     * 记的是「发起检查」的时刻而不是成功时刻：失败也算查过，
     * 否则断网时每次冷启动都发一次注定失败的请求；
     * 代价是刚好在没网时启动要等满 6 小时才再自动查，手动检查不受影响。
     */
    var lastAutoUpdateCheckAt: Long
        get() = sp.getLong("auto_update_last_check_at", 0L)
        set(v) = sp.edit().putLong("auto_update_last_check_at", v).apply()

    /**
     * 用户在更新弹窗点过「稍后」的构建号（0 = 没忽略过任何版本）。
     *
     * 自动提示只对「比这个更新的版本」再弹：同一版本关掉不再打扰，
     * 下一版发出来照常提醒。手动点「在线更新」不受这个值影响。
     */
    var dismissedUpdateCode: Int
        get() = sp.getInt("dismissed_update_code", 0)
        set(v) = sp.edit().putInt("dismissed_update_code", v).apply()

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
     * 模型分三档按任务类型自动分配；档位留空 = 回退主对话当前模型。
     *
     * 三档存的是**会话绑定串**（见 [encodeSessionBinding]），不是裸档案 id：
     * 一个档案下常常挂着十几个模型（MiniMax 那条就有 10 个），分档只让选档案
     * 等于把档位锁死在档案的默认模型上——想给写代码那档换个更强的子模型做不到。
     * 绑定串既兼容旧的纯 id（= 用档案默认模型），又能带子模型名，
     * 且引擎侧 [resolveSessionProfile] 早已支持解析，无需另开一条通路。 */

    /** 强模型绑定串：写代码 / 重构 / 修 bug 类任务。空=主对话当前模型。 */
    var teamModelStrong: String
        get() = sp.getString("team_model_strong", "") ?: ""
        set(value) { sp.edit().putString("team_model_strong", value).apply() }

    /** 中档模型绑定串：测试 / 调研 / 分析类任务。空=回退强模型档，再空回退当前模型。 */
    var teamModelMedium: String
        get() = sp.getString("team_model_medium", "") ?: ""
        set(value) { sp.edit().putString("team_model_medium", value).apply() }

    /** 轻量模型绑定串：文档 / 翻译 / 整理类任务。空=回退中档档，再空回退当前模型。 */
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

    // ==================== 生图 / 生视频 ====================

    /**
     * 生图配置。
     *
     * 为什么不复用 [profiles]：档案是「对话端点」的描述，带 apiType / 上下文窗口 /
     * 视觉开关这些对话专用字段；图、视频生成是另一套接口（提交任务→轮询→下载），
     * key 常常也是另一家的。混进去会让「切对话模型」顺手把生图模型切掉。
     *
     * apiKey 走 SecretStore 加密，与模型档案同一套（明文老数据能读，下次写入自动转密文）。
     */
    var imageCfg: MediaCfg
        get() = MediaCfg.fromJson(
            sp.getString("media_image_json", "") ?: "",
            defaultProvider = "zhipu",
            defaultModel = "cogview-3-flash",
        )
        set(v) = sp.edit().putString("media_image_json", v.toJson().toString()).apply()

    var videoCfg: MediaCfg
        get() = MediaCfg.fromJson(
            sp.getString("media_video_json", "") ?: "",
            defaultProvider = "zhipu",
            defaultModel = "cogvideox-flash",
        )
        set(v) = sp.edit().putString("media_video_json", v.toJson().toString()).apply()

    /** 生成结果落盘的根目录（图片进 Pictures/JiShu，视频进 Movies/JiShu）。 */
    var mediaSaveRoot: String
        get() = sp.getString("media_save_root", "/sdcard") ?: "/sdcard"
        set(v) = sp.edit().putString("media_save_root", v.trim().ifBlank { "/sdcard" }).apply()

    /** 悬浮胶囊开关：机枢不在前台时是否显示「我正在干什么」。 */
    var capsuleEnabled: Boolean
        get() = sp.getBoolean("capsule_enabled", true)
        set(v) = sp.edit().putBoolean("capsule_enabled", v).apply()

    /**
     * 自动返航：工具把界面带离机枢（启动别的 App、跳别的页面）后，
     * 拿到结果就自动回到对话页；整轮结束还在外面也兜底回一次。
     *
     * 默认开。关掉后机枢离开就留在外面，只靠悬浮胶囊上的「回到机枢 ›」。
     */
    var autoReturnToChat: Boolean
        get() = sp.getBoolean("auto_return_to_chat", true)
        set(v) = sp.edit().putBoolean("auto_return_to_chat", v).apply()

    /**
     * 通知优先：机枢不在前台时，审批 / 提问只发系统通知，不自动把 App 拉回前台、
     * 也不切当前会话（点通知再回来处理）。默认开。
     * 关闭 = 完全保留旧行为：被工具带离后靠「干完活自动回到对话页」把界面拉回来。
     */
    var notifyFirst: Boolean
        get() = sp.getBoolean("notify_first", true)
        set(v) = sp.edit().putBoolean("notify_first", v).apply()

    /** 「需要你处理」通知开关（审批 / 提问）。关掉后只更新中枢角标，不发系统通知。 */
    var notifyNeedsYou: Boolean
        get() = sp.getBoolean("notify_needs_you", true)
        set(v) = sp.edit().putBoolean("notify_needs_you", v).apply()

    /** 回合完成通知开关（后台运行 ≥ 10 秒的回合结束时提醒）。 */
    var notifyDone: Boolean
        get() = sp.getBoolean("notify_done", true)
        set(v) = sp.edit().putBoolean("notify_done", v).apply()

    /** 团队任务提醒开关（子 Agent 待审查 / 失败）。 */
    var notifyTeam: Boolean
        get() = sp.getBoolean("notify_team", true)
        set(v) = sp.edit().putBoolean("notify_team", v).apply()

    /**
     * 胶囊上次停在哪个形态：0 圆点 / 1 胶囊 / 2 卡片。
     *
     * 为什么持久化：用户把它拖到某个角落、缩成圆点，是「我就想让它待在那儿」的明确表达。
     * 下次开任务又鼓成一颗胶囊，等于每次都无视他的摆放。
     */
    var capsuleForm: Int
        get() = sp.getInt("capsule_form", 1)
        set(v) = sp.edit().putInt("capsule_form", v).apply()

    /** 胶囊左上角位置（px，屏幕坐标）。-1 表示还没拖过，走默认居中。 */
    var capsuleX: Int
        get() = sp.getInt("capsule_x", -1)
        set(v) = sp.edit().putInt("capsule_x", v).apply()

    var capsuleY: Int
        get() = sp.getInt("capsule_y", -1)
        set(v) = sp.edit().putInt("capsule_y", v).apply()

    /** 对话页是否显示虚拟屏小窗预览。默认关：没开虚拟屏时不占对话空间。 */
    var vdPreviewOnChat: Boolean
        get() = sp.getBoolean("vd_preview_on_chat", false)
        set(v) = sp.edit().putBoolean("vd_preview_on_chat", v).apply()

    /** 悬浮预览距顶部的偏移（dp）。用户拖到哪儿就停哪儿，别每次进来都弹回原位。 */
    var vdPreviewY: Int
        get() = sp.getInt("vd_preview_y", 120)
        set(v) = sp.edit().putInt("vd_preview_y", v).apply()

    /** 悬浮预览距左边的偏移（dp）。曾固定 4dp 贴左边缘，现在可随意拖。 */
    var vdPreviewX: Int
        get() = sp.getInt("vd_preview_x", 4)
        set(v) = sp.edit().putInt("vd_preview_x", v).apply()

    /**
     * 悬浮预览的宽度（dp）。高度不用存：按虚拟屏宽高比（3168/1440）算出来。
     *
     * 存宽不存高有原因：两个方向各自可调的话，用户很容易把窗拉成一个和虚拟屏
     * 不匹配的扁长/瘦高条，画面 letterbox 越来越宽、可点区域越来越小。
     * 只给一个「宽」自由度，比例始终对得上，点击坐标换算也永远正确。
     */
    var vdPreviewW: Int
        get() = sp.getInt("vd_preview_w", 64)
        set(v) = sp.edit().putInt("vd_preview_w", v).apply()
}
