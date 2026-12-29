package dev.jishu.agent.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.TaskStep
import dev.jishu.agent.core.scrubNullPlaceholders
import dev.jishu.agent.core.sanitizeHistory
import dev.jishu.agent.core.ToolCall
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 手写持久化（离线环境无 Room）。
 * 三张表：sessions / messages / checkpoints —— 对应 TaiXu 的「可恢复会话 + 文件 checkpoint」。
 */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "jishu.db", null, 18) {

    companion object {
        /**
         * FTS5 全文索引是否可用。
         * 建索引失败（个别系统 SQLite 未编译 FTS5）时置 false，
         * searchSessions 自动回退 LIKE，保证检索功能不挂。
         */
        @Volatile
        var ftsAvailable = false
            private set
    }

    /**
     * 开 WAL：写不再阻塞读，读也不再阻塞写。
     *
     * 为什么值得开：流式回复期间，UI 在不停读消息列表（刷新气泡），
     * 而引擎每轮边界要写库（追加消息、更新任务步骤）。
     * 默认 rollback journal 模式下，一次写会挡住所有读，表现为列表周期性卡一下。
     * WAL 让读写并发，代价只是多一个 -wal 附属文件，且崩溃时依然可恢复。
     *
     * 放 onOpen 而不是 onCreate：老库升级上来也要享受到，onCreate 只在新装时跑一次。
     */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // 个别系统 SQLite 可能不支持 WAL（极少见），失败不影响功能，只是退回默认模式
        runCatching { db.enableWriteAheadLogging() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE sessions(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                model_profile TEXT NOT NULL DEFAULT '',
                branch TEXT NOT NULL DEFAULT 'main',
                workdir TEXT NOT NULL DEFAULT '',
                character_id TEXT NOT NULL DEFAULT '',
                compact_upto INTEGER NOT NULL DEFAULT 0,
                compact_digest TEXT NOT NULL DEFAULT '',
                pinned INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0,
                ephemeral INTEGER NOT NULL DEFAULT 0
            )"""
        )
        // 会话列表按 updated_at 倒序排，没这个索引每次都要全表扫 + 排序
        db.execSQL("CREATE INDEX idx_session_updated ON sessions(updated_at DESC)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS team_tasks(
                id TEXT PRIMARY KEY,
                session_id INTEGER NOT NULL,
                project_dir TEXT NOT NULL DEFAULT '',
                title TEXT NOT NULL,
                instruction TEXT NOT NULL DEFAULT '',
                type TEXT NOT NULL DEFAULT 'CODE',
                status TEXT NOT NULL DEFAULT 'PENDING',
                branch TEXT NOT NULL DEFAULT '',
                workdir TEXT NOT NULL DEFAULT '',
                model_id TEXT NOT NULL DEFAULT '',
                character_id TEXT NOT NULL DEFAULT '',
                retries INTEGER NOT NULL DEFAULT 0,
                result TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_team_session ON team_tasks(session_id, updated_at DESC)")
        db.execSQL(
            """CREATE TABLE messages(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL DEFAULT '',
                reasoning TEXT NOT NULL DEFAULT '',
                tool_calls TEXT NOT NULL DEFAULT '',
                tool_call_id TEXT,
                tool_name TEXT,
                images TEXT NOT NULL DEFAULT '',
                ok INTEGER NOT NULL DEFAULT 1,
                ms INTEGER NOT NULL DEFAULT 0,
                reasoning_ms INTEGER NOT NULL DEFAULT 0,
                files TEXT NOT NULL DEFAULT '',
                model TEXT NOT NULL DEFAULT '',
                prompt_tokens INTEGER NOT NULL DEFAULT 0,
                completion_tokens INTEGER NOT NULL DEFAULT 0,
                cached_tokens INTEGER NOT NULL DEFAULT 0,
                gen_ms INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_msg_session ON messages(session_id, id)")
        db.execSQL(
            """CREATE TABLE checkpoints(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                path TEXT NOT NULL,
                backup TEXT NOT NULL,
                existed INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_ckpt_session ON checkpoints(session_id, id)")
        // v5：会话任务（todo）。steps 存「状态<TAB>标题」的多行文本，解析规则见 core/TaskLogic
        db.execSQL(
            """CREATE TABLE tasks(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                title TEXT NOT NULL,
                steps TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_task_session ON tasks(session_id, id)")
        // v15：会话级用量账本（新装库与 onUpgrade 共用同一段 DDL，见 createSessionUsageTable）
        createSessionUsageTable(db)
        // v16：同一提问的多版回答（重答/编辑重发保留旧版）。新装库直接建好
        createAnswerVariantsTable(db)
        // v7：全文检索索引（外部内容表 + 触发器同步），新装库直接建好
        createFtsIndex(db)
    }

    /**
     * 会话级用量账本。
     *
     * 为什么不复用全局那份 SharedPreferences JSON：那一份只能回答「今天总共花了多少」，
     * 回答不了「**这个**会话花了多少」。用户跑一个长任务烧掉几十万 token 时，
     * 需要知道是哪个会话烧的——尤其多个团队子任务并行烧完，全局数字毫无分辨力。
     *
     * 为什么不往 messages 表加 token 列：一次请求的 prompt_tokens 含整段历史，
     * 摊到单条消息上没有意义。按「会话 × 累计」存，语义才对得上用户的问题。
     */
    private fun createSessionUsageTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS session_usage(
                session_id INTEGER PRIMARY KEY,
                prompt_tokens INTEGER NOT NULL DEFAULT 0,
                completion_tokens INTEGER NOT NULL DEFAULT 0,
                cached_tokens INTEGER NOT NULL DEFAULT 0,
                requests INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v11 -> v12：多 Agent 团队任务表。只加表不改旧表，老会话照常打开
        if (oldVersion < 12) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS team_tasks(
                    id TEXT PRIMARY KEY,
                    session_id INTEGER NOT NULL,
                    project_dir TEXT NOT NULL DEFAULT '',
                    title TEXT NOT NULL,
                    instruction TEXT NOT NULL DEFAULT '',
                    type TEXT NOT NULL DEFAULT 'CODE',
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    branch TEXT NOT NULL DEFAULT '',
                    workdir TEXT NOT NULL DEFAULT '',
                    model_id TEXT NOT NULL DEFAULT '',
                    retries INTEGER NOT NULL DEFAULT 0,
                    result TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )"""
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_team_session ON team_tasks(session_id, updated_at DESC)")
        }
        // v12 -> v13：团队任务支持绑定专家角色（子 Agent 带人设干活）。只加列，老任务为空=无人设
        if (oldVersion < 13) {
            db.execSQL("ALTER TABLE team_tasks ADD COLUMN character_id TEXT NOT NULL DEFAULT ''")
        }
        // 版本 1 起：不做破坏性迁移，后续版本必须写前向迁移（学 TaiXu 的 Room 迁移铁律）
        // v1 -> v2：消息支持多模态图片，加一列存本地路径 JSON
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE messages ADD COLUMN images TEXT NOT NULL DEFAULT ''")
        }
        // v2 -> v3：工具结果的成功/失败要落库，否则重开会话只能靠文本前缀猜，会把「用户拒绝」错标成成功
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE messages ADD COLUMN ok INTEGER NOT NULL DEFAULT 1")
        }
        // v3 -> v4：工具耗时落库。不存的话重开会话时间线卡片全是 0.0s，等于假数据
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE messages ADD COLUMN ms INTEGER NOT NULL DEFAULT 0")
        }
        // v4 -> v5：新增任务表。只加表不改旧表，老会话照常打开
        if (oldVersion < 5) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS tasks(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    session_id INTEGER NOT NULL,
                    title TEXT NOT NULL,
                    steps TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )"""
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_task_session ON tasks(session_id, id)")
        }
        // v5 -> v6：思考块要显示「想了多久」，以及每个会话可以单独绑定模型档案
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE messages ADD COLUMN reasoning_ms INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sessions ADD COLUMN model_profile TEXT NOT NULL DEFAULT ''")
        }
        // v6 -> v7：会话检索从 LIKE 全表扫升级为 FTS4 全文索引。
        // 旧实现 searchSessions 用 content LIKE '%kw%' 在 messages 上全表扫，
        // 消息量上万后每次搜索都要读整表。FTS4 用倒排索引，查询复杂度与结果数相关而非表大小。
        if (oldVersion < 7) {
            createFtsIndex(db)
            // 只有索引真的建成了才回填。系统 SQLite 未编译 FTS5 时（OPPO 部分机型如此），
            // messages_fts 表根本不存在，这条 INSERT 会抛 SQLiteException；而 onUpgrade 的异常
            // 会一路冒到 getReadableDatabase，让 AppState 构造失败、启动即崩。
            // 再套一层 try-catch：触发器或回填仍可能因磁盘/权限失败，不能拖垮整个升级。
            // 回填失败不影响使用——索引为空时 searchSessions 自动走 LIKE 兜底。
            if (ftsAvailable) {
                try {
                    db.execSQL(
                        """INSERT INTO messages_fts(docid, session_id, content)
                           SELECT id, session_id, content FROM messages"""
                    )
                } catch (e: Exception) {
                    // 索引留空即可，检索降级 LIKE，功能不挂
                }
            }
        }
        // v8：会话列表 ORDER BY updated_at 的索引。IF NOT EXISTS 保证重复迁移不炸
        if (oldVersion < 8) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_session_updated ON sessions(updated_at DESC)")
        }
        // v9：分支隔离开发——会话绑定 git 分支与工作副本目录。
        // 主对话 branch=main/workdir=项目主目录；项目对话 branch=session-<id>/workdir=副本。
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN branch TEXT NOT NULL DEFAULT 'main'")
            db.execSQL("ALTER TABLE sessions ADD COLUMN workdir TEXT NOT NULL DEFAULT ''")
        }
        // v10：角色独立对话（像 Eta）——会话绑定角色，点角色开/切该角色专属会话。
        if (oldVersion < 10) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN character_id TEXT NOT NULL DEFAULT ''")
        }
        // v11：用户消息的非图片附件落库。不存的话重开会话文件附件全丢，气泡里只剩图片
        if (oldVersion < 11) {
            db.execSQL("ALTER TABLE messages ADD COLUMN files TEXT NOT NULL DEFAULT ''")
        }
        // v14：压缩改为「归档水位线」，不再删原文。
        //
        // 旧实现 compressAt 把早期消息折成一条 SYSTEM 摘要后用 replaceMessages 整表重写，
        // 被压缩的原文从此不存在——用户翻不到、导出没有、备份也没有，是「静默毁数据」。
        // 现在只推进水位线 upto（= 最后一条已归档消息的 id），模型侧看到「摘要 + upto 之后」，
        // 界面与导出照旧读全部原文。两列都加默认值：老库升级上来 upto=0 表示从未压缩过。
        if (oldVersion < 14) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN compact_upto INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sessions ADD COLUMN compact_digest TEXT NOT NULL DEFAULT ''")
        }
        // v15：会话级用量账本。只加新表、不动旧表，老会话照常打开；
        // 存量会话没有对应行 = 用量 0，与「这个会话还没花过」语义一致，不需要回填。
        if (oldVersion < 15) {
            createSessionUsageTable(db)
        }
        // v16：三样一起加（同一次迁移，免得再过一版）
        //  - messages.model：这条回复是哪个模型写的（时间戳行里显示模型名要用）
        //  - sessions.pinned / archived：会话置顶与归档（列表排序与筛选）
        //  - answer_variants：同一提问的多个回答（重答/编辑重发保留旧版，可切上一版下一版）
        if (oldVersion < 16) {
            db.execSQL("ALTER TABLE messages ADD COLUMN model TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE sessions ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sessions ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
            createAnswerVariantsTable(db)
        }
        // v17：临时会话（离开即删、不进历史、不写记忆）。只加一列，旧会话默认 ephemeral=0
        if (oldVersion < 17) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN ephemeral INTEGER NOT NULL DEFAULT 0")
        }
        // v18：每条助手回复的真实用量（服务端 usage）与生成耗时（首个增量 → 流结束）。
        // 只加列，老消息默认 0 = 没记录：界面据此回退到按字数估算并标 ≈，不需要回填。
        if (oldVersion < 18) {
            db.execSQL("ALTER TABLE messages ADD COLUMN prompt_tokens INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE messages ADD COLUMN completion_tokens INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE messages ADD COLUMN cached_tokens INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE messages ADD COLUMN gen_ms INTEGER NOT NULL DEFAULT 0")
        }
    }

    /**
     * 建「同一提问的多版回答」表。onCreate 与 onUpgrade 共用，避免两处漂移。
     *
     * 口径：表里放的是**非当前版**（当前版永远在 messages 表里那张 assistant 行）。
     * 切版本 = 把当前版存进来、把目标版换出去。所以「总版数 = 表里条数 + 1」，
     * 这个不变量让「当前是哪一版」不用额外列也能算出来。
     */
    fun createAnswerVariantsTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS answer_variants(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                user_msg_id INTEGER NOT NULL,
                content TEXT NOT NULL DEFAULT '',
                reasoning TEXT NOT NULL DEFAULT '',
                model TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_variant_session ON answer_variants(session_id, user_msg_id)"
        )
    }
    /**
     * 建 FTS5 全文索引表 + 三个同步触发器。
     * onCreate（新装库）与 onUpgrade（老库升级）共用，避免两处逻辑漂移。
     *
     * 为什么用 FTS5 + trigram 而不是 FTS4：
     * - 会话以中文为主，FTS4 默认分词器把连续中文当一个词，搜「天气」匹配不到「今天天气很好」；
     * - trigram 分词器按任意 3 字符滑窗建索引，天然支持中文子串检索（本机 SQLite 3.44.3 已确认支持）。
     *
     * 外部内容表（content="messages"）：FTS 只存倒排索引不存正文，正文仍以 messages 为准，
     * 靠触发器同步，避免双写不一致。rowid 显式映射到 messages.id，删除/更新才能精确定位。
     *
     * 建表失败（个别系统 SQLite 未编译 FTS5）时置 ftsAvailable=false，检索回退 LIKE。
     */
    private fun createFtsIndex(db: SQLiteDatabase) {
        try {
            db.execSQL(
                """CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts5(
                    content,
                    session_id UNINDEXED,
                    content="messages",
                    tokenize="trigram"
                )"""
            )
            // 触发器保证 messages 增删改时 FTS 索引自动同步，无需业务层手动维护。
            // 注意 FTS5 外部内容表用 rowid 对应 messages.id，且必须显式写 rowid 列。
            db.execSQL(
                """CREATE TRIGGER IF NOT EXISTS messages_ai AFTER INSERT ON messages BEGIN
                    INSERT INTO messages_fts(rowid, session_id, content)
                    VALUES (new.id, new.session_id, new.content);
                END"""
            )
            db.execSQL(
                """CREATE TRIGGER IF NOT EXISTS messages_ad AFTER DELETE ON messages BEGIN
                    DELETE FROM messages_fts WHERE rowid = old.id;
                END"""
            )
            db.execSQL(
                """CREATE TRIGGER IF NOT EXISTS messages_au AFTER UPDATE ON messages BEGIN
                    UPDATE messages_fts SET session_id = new.session_id, content = new.content
                    WHERE rowid = old.id;
                END"""
            )
            ftsAvailable = true
        } catch (e: Exception) {
            // 系统 SQLite 未编译 FTS5：放弃索引，检索走 LIKE 兜底，功能不挂
            ftsAvailable = false
        }
    }
}

data class SessionMeta(
    val id: Long,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int,
    val branch: String = "main",
    val workdir: String = "",
    val characterId: String = "",
    /** 会话绑定的模型档案 id；空串 = 跟随全局默认。列表页据此显示每个会话用哪个模型 */
    val modelProfile: String = "",
    /** 置顶：列表里排在前面（不受最近更新影响），借 dsh-Go 的会话治理思路 */
    val pinned: Boolean = false,
    /** 已归档：列表默认不显示，可在「已归档」筛选里找回 */
    val archived: Boolean = false,
    /** 临时会话：不进历史列表、不写记忆、离开即删（只应出现在当前打开会话上，列表查询已过滤） */
    val ephemeral: Boolean = false,
)

/** 搜索结果：会话 + 一句命中上下文（标题命中时为空） */
data class SessionHit(val meta: SessionMeta, val snippet: String)

/**
 * 一个会话的全部绑定信息，由 [SessionRepo.sessionBindings] 一次查出。
 *
 * [exists] 为 false 表示该会话行已不存在——老的单字段读取各自用空串兜底，
 * 但 [SessionRepo.sessionBranchWorkdir] 的三处调用方（删会话清理、git 状态、合并）都靠
 * null 判断「会话已经没了」，所以这个区分必须保留，不能一律返回空对象。
 */
data class SessionBindings(
    val characterId: String = "",
    val modelProfile: String = "",
    val branch: String = "main",
    val workdir: String = "",
    val exists: Boolean = false
)

/**
 * 一个会话累计消耗的 token。
 *
 * 没有对应行的会话返回全 0，语义就是「这个会话还没花过 token」，
 * 不区分「没记录」和「花了 0」——两者对用户是同一件事。
 */
data class SessionUsage(
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val cachedTokens: Long = 0,
    val requests: Long = 0,
) {
    val totalTokens: Long get() = promptTokens + completionTokens

    /** 缓存命中率（%）；没有输入 token 时返回 -1 表示「暂无数据」，与 [dev.jishu.agent.core.UsageSnapshot] 同口径 */
    val cacheHitRate: Int
        get() = if (promptTokens <= 0L) -1 else ((cachedTokens * 100) / promptTokens).toInt()

    val isEmpty: Boolean get() = requests <= 0L && totalTokens <= 0L
}

class SessionRepo(context: Context) {

    private companion object {
        /**
         * 新建会话的默认标题。
         *
         * 抽成常量是因为它被三处用到，且其中一处（[autoTitleIfDefault]）靠它做
         * 「这个标题是不是用户还没改过」的判定。三处写成三个字面量时，
         * 哪天改了默认文案，自动起名就会因为比字符串对不上而永远不生效。
         */
        const val DEFAULT_TITLE = "新会话"

        /**
         * 单会话保留的消息条数上限，超出后裁掉最老的**已归档**消息（见 [trimSessionMessages]）。
         *
         * 从 600 提到 3000：压缩改成「水位线归档」之后，库里存的是完整原文，
         * 600 条对长任务太紧（一次几十轮工具调用就能堆到上千条），
         * 会在用户回看时发现「中间断了一截」。3000 条约等于 150~250 轮工具调用，
         * 单会话按 SQLite 常规文本体积算仍在几十 MB 量级，且真正超限时只裁归档段。
         */
        const val MAX_MESSAGES_PER_SESSION = 3000

        /** 每追加多少次才查一次条数（见 [maybeTrimSessionMessages]）。 */
        const val TRIM_CHECK_INTERVAL = 32

        /**
         * messages 表的「消息主体列」——不含 id / session_id / created_at。
         *
         * 抽常量是因为这条清单原先在两处各写一份且**顺序不同**：
         * [loadMessages] 把 files 放在最后，[forkSession] 把 files 放在 ok 之前，
         * 加列时只改一处就会出现「读出来的 ok 其实是 files」这类静默错位。
         * 现在读取与分支复制共用这一份，加字段只改这里。
         */
        /**
         * v16 起末尾追加两列：`model`（这条回复是哪个模型写的，时间戳行显示用）、
         * `created_at`（消息时间）。
         *
         * 只能**追加**不能插队：forkSession 与 loadMessages 都按下标硬取 0..10，
         * 插到中间会让「读出来的 ok 其实是 files」。
         */
        const val MESSAGE_BODY_COLUMNS =
            "role, content, reasoning, tool_calls, tool_call_id, tool_name, images, files, ok, ms, reasoning_ms, model, created_at, prompt_tokens, completion_tokens, cached_tokens, gen_ms"
    }

    /** 每个会话自上次进程启动以来追加了多少条消息，用于给裁剪检查降频。 */
    private val trimCounters = java.util.concurrent.ConcurrentHashMap<Long, Int>()

    /** 数据库连接暴露给 TeamRepo 共用：同名 helper 各开一份会有连接竞争，团队任务表与会话表同库。 */
    internal val db = Db(context.applicationContext)

    fun createSession(
        title: String = DEFAULT_TITLE,
        branch: String = "main",
        workdir: String = "",
        characterId: String = "",
        ephemeral: Boolean = false,
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("title", title)
            put("created_at", now)
            put("updated_at", now)
            put("branch", branch)
            put("workdir", workdir)
            put("character_id", characterId)
            put("ephemeral", if (ephemeral) 1 else 0)
        }
        return db.writableDatabase.insert("sessions", null, cv)
    }

    /** 该会话是否临时会话。 */
    fun isEphemeral(sessionId: Long): Boolean =
        db.readableDatabase.rawQuery(
            "SELECT 1 FROM sessions WHERE id=? AND ephemeral=1 LIMIT 1",
            arrayOf(sessionId.toString())
        ).use { it.moveToFirst() }

    /**
     * 清掉所有残留的临时会话（含消息、任务、checkpoint、用量），返回删掉的会话数。
     * 启动时在 IO 线程调用，清掉上个进程被杀死后留下的临时数据。
     */
    fun purgeEphemeral(): Int {
        val ids = mutableListOf<Long>()
        db.readableDatabase.rawQuery("SELECT id FROM sessions WHERE ephemeral=1", null).use { c ->
            while (c.moveToNext()) ids += c.getLong(0)
        }
        ids.forEach { deleteSession(it) }
        return ids.size
    }

    /**
     * 角色独立对话：找该角色最近更新的**未归档**会话，没有返回 null。
     *
     * 过滤 archived 同上：角色入口是「点这个角色就进它的会话」，
     * 归档过的会话不该被它翻出来（否则归档又白做）。归档后点角色会新建一个，符合直觉。
     */
    fun findSessionByCharacter(characterId: String): SessionMeta? {
        if (characterId.isBlank()) return null
        db.readableDatabase.rawQuery(
            """SELECT id, title, updated_at, character_id FROM sessions
               WHERE character_id = ? AND archived=0 AND ephemeral=0 ORDER BY updated_at DESC LIMIT 1""",
            arrayOf(characterId)
        ).use { c ->
            if (c.moveToNext()) {
                return SessionMeta(c.getLong(0), c.getString(1), c.getLong(2), 0, characterId = c.getString(3))
            }
        }
        return null
    }

    /** 角色独立对话：把会话绑到角色（新建/切换角色会话时回写）。 */
    fun setSessionCharacter(sessionId: Long, characterId: String) {
        val cv = ContentValues().apply { put("character_id", characterId) }
        db.writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId.toString()))
    }

    /**
     * 一次查出会话的全部绑定信息：角色 / 模型档案 / 分支 / 工作副本。
     *
     * 以前这三样各有一条 `SELECT ... WHERE id=?`，切会话时会连着发 3 次，
     * 每次都要过一趟 SQLite 游标；合并成一条减少往返，也避免三处列名各自漂移。
     * 会话不存在时返回全空值，语义与各单字段读取一致（空串 / "main"）。
     */
    fun sessionBindings(sessionId: Long): SessionBindings = db.readableDatabase.rawQuery(
        "SELECT character_id, model_profile, branch, workdir FROM sessions WHERE id = ?",
        arrayOf(sessionId.toString())
    ).use { c ->
        if (c.moveToFirst()) {
            SessionBindings(
                characterId = c.getString(0).orEmpty(),
                modelProfile = c.getString(1).orEmpty(),
                branch = c.getString(2).takeUnless { it.isNullOrBlank() } ?: "main",
                workdir = c.getString(3).orEmpty(),
                exists = true
            )
        } else {
            SessionBindings()
        }
    }

    /** 角色独立对话：读会话绑定的角色 id（切会话时同步给引擎），没有返回空串。 */
    fun sessionCharacter(sessionId: Long): String = sessionBindings(sessionId).characterId

    /**
     * 角色 id 重绑：把会话、团队任务上指向 oldId 的记录改到 newId。
     * 用于旧内置预设合并到专家条目时保住「哪个会话/哪个子任务绑了谁」——
     * 不搬的话迁移后那些会话会变成无角色，团队任务重跑也会丢人设。
     * 返回改动行数（会话 + 团队任务）。
     */
    fun rebindCharacter(oldId: String, newId: String): Int {
        if (oldId.isBlank() || newId.isBlank() || oldId == newId) return 0
        val cv = ContentValues().apply { put("character_id", newId) }
        var n = db.writableDatabase.update("sessions", cv, "character_id = ?", arrayOf(oldId))
        n += runCatching {
            db.writableDatabase.update("team_tasks", cv, "character_id = ?", arrayOf(oldId))
        }.getOrDefault(0)
        return n
    }

    /** 新建对话切好分支+工作副本后，把 branch/workdir 回写会话行。 */
    fun updateSessionBranch(sessionId: Long, branch: String, workdir: String) {
        val cv = ContentValues().apply { put("branch", branch); put("workdir", workdir) }
        db.writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId.toString()))
    }

    /** 取会话的 (branch, workdir)，供 BuildTool 定位当前对话的工作副本；不存在返回 null。 */
    fun sessionBranchWorkdir(sessionId: Long): Pair<String, String>? =
        sessionBindings(sessionId).takeIf { it.exists }?.let { it.branch to it.workdir }

    /**
     * 最近更新的会话 id。
     *
     * 启动时只需要这一个值，没必要像 listSessions() 那样把全部会话连消息数一起查出来
     * 再取第一个——那里面每个会话都带一个 COUNT 子查询，会话多了纯属浪费。
     */
    /** 会话是否还存在（用户可能已经删掉了上次停留的那个）。 */
    fun sessionExists(id: Long): Boolean =
        db.readableDatabase.rawQuery(
            "SELECT 1 FROM sessions WHERE id=? LIMIT 1", arrayOf(id.toString())
        ).use { it.moveToFirst() }

    /**
     * 最近更新的**未归档**会话 id；没有就返回 null。
     *
     * 必须过滤 archived：冷启动恢复、删会话后的落脚点都走这里，
     * 不过滤的话用户刚归档的会话一重启又被打开——「归档」等于白做。
     * 全部会话都被归档时返回 null，调用方会新建一个会话，这是合理的兜底。
     */
    fun latestSessionId(): Long? =
        db.readableDatabase.rawQuery(
            "SELECT id FROM sessions WHERE archived=0 AND ephemeral=0 ORDER BY updated_at DESC LIMIT 1", null
        ).use { if (it.moveToFirst()) it.getLong(0) else null }

    /**
     * 全部会话，按最近更新倒序，附带各自的消息条数。
     *
     * 消息数用 LEFT JOIN + GROUP BY 一次算完，不用相关子查询：
     * 原来每个会话都带一个 (SELECT COUNT(*) ...)，会话一多就是 N 次子查询；
     * 现在走 idx_msg_session 索引做一次分组聚合，成本与会话数基本无关。
     */
    fun listSessions(): List<SessionMeta> {
        val out = mutableListOf<SessionMeta>()
        db.readableDatabase.rawQuery(
            """SELECT s.id, s.title, s.updated_at, COUNT(m.id), s.branch, s.workdir, s.character_id,
                      s.model_profile, s.pinned, s.archived
               FROM sessions s LEFT JOIN messages m ON m.session_id = s.id
               WHERE s.ephemeral=0
               GROUP BY s.id, s.title, s.updated_at, s.branch, s.workdir, s.character_id,
                        s.model_profile, s.pinned, s.archived
               ORDER BY s.pinned DESC, s.updated_at DESC""",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += SessionMeta(
                    c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3),
                    branch = c.getString(4) ?: "main",
                    workdir = c.getString(5) ?: "",
                    characterId = c.getString(6) ?: "",
                    modelProfile = c.getString(7) ?: "",
                    pinned = c.getInt(8) != 0,
                    archived = c.getInt(9) != 0,
                )
            }
        }
        return out
    }

    /** 置顶 / 取消置顶。置顶的排在最前，不与「最近更新」抢位。 */
    fun setSessionPinned(sessionId: Long, pinned: Boolean) {
        db.writableDatabase.update(
            "sessions",
            ContentValues().apply { put("pinned", if (pinned) 1 else 0) },
            "id=?", arrayOf(sessionId.toString())
        )
    }

    /** 归档 / 取消归档。归档只是列表里收起，消息一条不动。 */
    fun setSessionArchived(sessionId: Long, archived: Boolean) {
        db.writableDatabase.update(
            "sessions",
            ContentValues().apply { put("archived", if (archived) 1 else 0) },
            "id=?", arrayOf(sessionId.toString())
        )
    }

    /**
     * 这个会话的标题是否还是默认的「新会话」。
     *
     * 自动起名前必须先问这一句：已经起过名的会话不该再花一次模型调用，
     * 也不能覆盖用户手动改的名字。
     *
     * 为什么做成方法而不是让调用方比对 [DEFAULT_TITLE] 常量：
     * 那个常量在 private companion 里，暴露出去等于把「什么是默认标题」
     * 这个判定散到各处。以后改默认文案时，只要改这里一处就全对。
     */
    fun isDefaultTitle(sessionId: Long): Boolean =
        sessionTitle(sessionId) == DEFAULT_TITLE

    /**
     * 读取会话当前标题；会话不存在时返回 null。
     *
     * 不走 listSessions：那要 LEFT JOIN messages 再 GROUP BY 全表，只为拿一个字段不值当。
     */
    fun sessionTitle(sessionId: Long): String? = db.readableDatabase.rawQuery(
        "SELECT title FROM sessions WHERE id = ?",
        arrayOf(sessionId.toString())
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** 重命名会话：标题去空白，空标题保留原标题（不允许改成空）。 */
    fun renameSession(sessionId: Long, title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty()) return false
        val cv = ContentValues().apply { put("title", t) }
        return db.writableDatabase.update("sessions", cv, "id = ?", arrayOf(sessionId.toString())) > 0
    }

    /**
     * 标题或正文命中关键词的会话，附带命中片段。
     *
     * 主路径走 FTS5 倒排索引（[Db.ftsAvailable] 为真且关键词 ≥3 字符时）：
     * trigram 分词器按 3 字符滑窗建索引，查询复杂度与结果数相关而非消息表大小。
     * 两类情况回退 LIKE 全表扫，保证功能不挂：
     *   1) 关键词 <3 字符 —— trigram 无法为不足 3 字符的序列建索引，硬走 MATCH 会漏召回；
     *   2) 系统 SQLite 未编译 FTS5 或 MATCH 查询抛异常。
     */
    fun searchSessions(q: String): List<SessionHit> {
        val query = q.trim()
        if (query.isEmpty()) return emptyList()
        val kw = "%$query%"

        if (Db.ftsAvailable && query.length >= 3) {
            // FTS5 双引号内是字符串短语；内嵌双引号需翻倍转义，否则 MATCH 语法会崩
            val phrase = "\"" + query.replace("\"", "\"\"") + "\""
            // 查询或行映射抛异常时 runCatching 整体失败，半成品结果随局部变量一起丢弃，
            // 自然落到下面的 LIKE 兜底，不需要手动 clear。
            runCatching {
                searchHits(
                    where = "(s.title LIKE ? OR s.id IN " +
                        "(SELECT session_id FROM messages_fts WHERE messages_fts MATCH ?)) AND s.ephemeral=0",
                    args = arrayOf(kw, kw, phrase),
                    query = query,
                )
            }.onSuccess { return it }
        }

        return searchHits(
            where = "(s.title LIKE ? OR EXISTS (SELECT 1 FROM messages m3 " +
                "WHERE m3.session_id = s.id AND m3.content LIKE ?)) AND s.ephemeral=0",
            args = arrayOf(kw, kw, kw),
            query = query,
        )
    }

    /**
     * [searchSessions] 的共用查询体：FTS 主路径与 LIKE 兜底只差 WHERE 子句。
     *
     * 两条路径的列顺序、行映射、命中片段逻辑完全一致，抽出来避免改一处漏一处。
     * [where] 里第一个 ? 是 messages.m2 的 LIKE（取命中片段），
     * 第二、三个 ? 是 sessions 侧的匹配条件，所以 args 恒为 3 个且首项固定是 kw。
     */
    private fun searchHits(where: String, args: Array<String>, query: String): List<SessionHit> {
        val out = mutableListOf<SessionHit>()
        db.readableDatabase.rawQuery(
            """SELECT s.id, s.title, s.updated_at,
                      (SELECT COUNT(*) FROM messages m WHERE m.session_id = s.id) AS cnt,
                      (SELECT m2.content FROM messages m2
                         WHERE m2.session_id = s.id AND m2.content LIKE ?
                         ORDER BY m2.id LIMIT 1) AS hit,
                      s.branch, s.workdir, s.character_id, s.model_profile,
                      s.pinned, s.archived
               FROM sessions s
               WHERE $where
               ORDER BY s.pinned DESC, s.updated_at DESC""",
            args
        ).use { c ->
            while (c.moveToNext()) {
                val meta = SessionMeta(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3),
                    branch = c.getString(5) ?: "main",
                    workdir = c.getString(6) ?: "",
                    characterId = c.getString(7) ?: "",
                    modelProfile = c.getString(8) ?: "",
                    pinned = c.getInt(9) != 0,
                    archived = c.getInt(10) != 0)
                out += SessionHit(meta, snippetAround(c.getString(4), query))
            }
        }
        return out
    }

    private fun snippetAround(text: String?, q: String): String {
        if (text.isNullOrBlank()) return ""
        val i = text.indexOf(q, ignoreCase = true)
        if (i < 0) return text.take(50).replace("\n", " ")
        val from = (i - 18).coerceAtLeast(0)
        val to = (i + q.length + 40).coerceAtMost(text.length)
        return (if (from > 0) "…" else "") +
                text.substring(from, to).replace("\n", " ") +
                (if (to < text.length) "…" else "")
    }

    /** 导出成 Markdown：思考过程折叠、工具结果用代码块，图片只记数量 */
    fun exportMarkdown(sessionId: Long): String {
        val meta = listSessions().firstOrNull { it.id == sessionId }
            ?: SessionMeta(sessionId, "会话", System.currentTimeMillis(), 0)
        val msgs = loadMessages(sessionId)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        sb.append("# ").append(meta.title.ifBlank { "未命名会话" }).append("\n\n")
        sb.append("- 会话 ID：").append(sessionId).append("\n")
        sb.append("- 导出时间：").append(fmt.format(Date())).append("\n")
        sb.append("- 消息数：").append(msgs.size).append("\n\n---\n\n")
        for (m in msgs) {
            when (m.role) {
                Role.USER -> sb.append("## 🧑 我\n\n")
                Role.ASSISTANT -> sb.append("## 🤖 机枢\n\n")
                Role.TOOL -> sb.append("## 🛠 工具 · ").append(m.toolName ?: "result").append("\n\n")
                Role.SYSTEM -> sb.append("## ⚙️ 系统\n\n")
            }
            if (m.reasoning.isNotBlank()) {
                sb.append("<details><summary>思考过程</summary>\n\n")
                sb.append(m.reasoning).append("\n\n</details>\n\n")
            }
            if (m.toolCalls.isNotEmpty()) {
                sb.append("**调用工具**：")
                sb.append(m.toolCalls.joinToString("、") { it.name })
                sb.append("\n\n")
            }
            if (m.content.isNotBlank()) {
                if (m.role == Role.TOOL) {
                    sb.append("```\n").append(m.content).append("\n```\n\n")
                } else {
                    sb.append(m.content).append("\n\n")
                }
            }
            if (m.images.isNotEmpty()) sb.append("（含 ").append(m.images.size).append(" 张图片，未导出）\n\n")
        }
        return sb.toString()
    }

    /**
     * 自动起名：**只在标题还是默认「新会话」时**才写入，返回是否真的改了。
     *
     * 为什么必须带 `AND title=?` 条件：用户手动改过的名字是明确意图，
     * 下次对话结束再被自动覆盖一次，等于改名功能形同虚设。
     * 条件写在 SQL 里而不是「先查再写」：两步之间有竞态（另一条线程刚改名），
     * 而且多一次查询；交给 SQLite 的条件更新是原子的。
     */
    fun autoTitleIfDefault(sessionId: Long, title: String): Boolean {
        val t = title.trim().take(40)
        if (t.isEmpty() || t == DEFAULT_TITLE) return false
        val cv = ContentValues().apply { put("title", t) }
        return db.writableDatabase.update(
            "sessions", cv, "id = ? AND title = ?",
            arrayOf(sessionId.toString(), DEFAULT_TITLE),
        ) > 0
    }

    fun touchSession(sessionId: Long, titleIfDefault: String? = null) {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply { put("updated_at", now) }
        if (titleIfDefault != null) cv.put("title", titleIfDefault.take(40))
        db.writableDatabase.update("sessions", cv, "id=?", arrayOf(sessionId.toString()))
    }

    fun deleteSession(sessionId: Long) {
        db.writableDatabase.delete("messages", "session_id=?", arrayOf(sessionId.toString()))
        // 多版回答也要跟着删：留着会在会话 id 被复用时串到新会话头上
        db.writableDatabase.delete("answer_variants", "session_id=?", arrayOf(sessionId.toString()))
        db.writableDatabase.delete("checkpoints", "session_id=?", arrayOf(sessionId.toString()))
        // 任务属于会话：会话删了还留着任务行，会在下次同 id 复用时串到新会话里
        db.writableDatabase.delete("tasks", "session_id=?", arrayOf(sessionId.toString()))
        // 用量同理：留着会在 id 复用时把上一个会话的花费算到新会话头上
        db.writableDatabase.delete("session_usage", "session_id=?", arrayOf(sessionId.toString()))
        db.writableDatabase.delete("sessions", "id=?", arrayOf(sessionId.toString()))
    }

    /**
     * 把一条 [ChatMessage] 映射成 messages 表的一行。
     *
     * 为什么抽出来：实时追加、备份导入、分支复制三处原先各写一份 ContentValues，
     * 字段一多必然漏 —— 实际就漏过：importSession 少了 files 列，
     * 备份恢复后所有附件凭空消失（正文还在，点附件没反应）。
     * 统一到这一处后，以后加字段只改这里，三条写入路径一起生效。
     *
     * @param createdAt 落库时间：实时追加用当前时间，导入备份用备份里的原始时间
     */
    private fun messageValues(sessionId: Long, msg: ChatMessage, createdAt: Long): ContentValues {
        val tcJson = if (msg.toolCalls.isEmpty()) "" else JSONArray().apply {
            msg.toolCalls.forEach { tc ->
                put(JSONObject().apply {
                    put("id", tc.id); put("name", tc.name); put("arguments", tc.arguments)
                })
            }
        }.toString()
        return ContentValues().apply {
            put("session_id", sessionId)
            put("role", msg.role.name)
            put("content", msg.content)
            put("reasoning", msg.reasoning)
            put("tool_calls", tcJson)
            put("tool_call_id", msg.toolCallId)
            put("tool_name", msg.toolName)
            put("images", if (msg.images.isEmpty()) "" else JSONArray().apply {
                msg.images.forEach { put(it) }
            }.toString())
            put("files", if (msg.files.isEmpty()) "" else JSONArray().apply {
                msg.files.forEach { f ->
                    put(JSONObject().apply {
                        put("path", f.path); put("name", f.name)
                        put("isImage", f.isImage); put("size", f.size)
                    })
                }
            }.toString())
            put("ok", if (msg.toolOk) 1 else 0)
            put("ms", msg.ms)
            put("reasoning_ms", msg.reasoningMs)
            put("model", msg.model)
            put("prompt_tokens", msg.promptTokens)
            put("completion_tokens", msg.completionTokens)
            put("cached_tokens", msg.cachedTokens)
            put("gen_ms", msg.genMs)
            put("created_at", createdAt)
        }
    }

    /**
     * 追加一条消息，返回落库后的行主键（失败返回 -1）。
     *
     * 必须返回主键：界面里流式落下来的消息如果拿不到主键，dbId 就是 0，
     * 于是「删除这一条」「切回答版本」这类按主键定位的操作全都会失效
     * （旧实现用下标重数；现在改用主键，就得让写入方把主键带回去）。
     */
    fun appendMessage(sessionId: Long, msg: ChatMessage): Long {
        val id = db.writableDatabase.insert(
            "messages", null, messageValues(sessionId, msg, System.currentTimeMillis())
        )
        touchSession(sessionId)
        maybeTrimSessionMessages(sessionId)
        return id
    }

    /**
     * 每 [TRIM_CHECK_INTERVAL] 次追加才真正去查一次条数。
     *
     * 为什么不每次都查：COUNT 本身走 (session_id,id) 覆盖索引不算贵，
     * 但每追加一条消息都要多一次 execute，长任务里几百次追加累计是可观的；
     * 而「超过 600」是个缓慢变化的条件，没必要逐条精确判断。
     * 每 32 次查一次，最坏情况只是短暂超出上限 32 条，随即被裁回稳态。
     * 计数器放内存：进程重启后从 0 开始，只是首轮检查推迟最多 32 次追加。
     */
    private fun maybeTrimSessionMessages(sessionId: Long) {
        val n = trimCounters.merge(sessionId, 1) { a, b -> a + b } ?: 1
        if (n % TRIM_CHECK_INTERVAL != 0) return
        trimSessionMessages(sessionId)
    }

    /**
     * 单会话消息条数上限，超出后裁掉最老的**已归档**消息。
     *
     * 为什么需要：一次长任务（几十轮工具调用）就能在一个会话里堆出上千条消息，
     * 而这些消息会全量读进内存。之前没有任何上限，表只增不减——
     * 设备上实测两个会话已攒 199 条，其中一个 131 条，
     * 按正常使用强度几个月就到几千条，表现为「打开老会话卡一两秒」「滚动掉帧」。
     *
     * 为什么只删已归档的：旧实现不管三七二十一删最老的 N 条，而压缩又是「按水位线归档」，
     * 两者叠加会出现「原文根本没被任何摘要覆盖，却被裁掉了」——用户翻不到、也恢复不了。
     * 现在只在 compact_upto 之前裁：那部分内容已经被摘要收进去了，
     * 删掉损失的是「逐字原文」而不是「信息本身」，未归档的消息一条不动。
     *
     * 上限提到 [MAX_MESSAGES_PER_SESSION]：归档水位之前允许留更多原文供回看，
     * 真到要裁的时候也只是裁最老的归档段。
     */
    private fun trimSessionMessages(sessionId: Long) {
        // 只在确实超了的时候才动，正常情况下零开销（一条 COUNT，走 (session_id,id) 索引）
        val wdb = db.writableDatabase
        val n = wdb.rawQuery(
            "SELECT COUNT(*) FROM messages WHERE session_id=?", arrayOf(sessionId.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        if (n <= MAX_MESSAGES_PER_SESSION) return
        // 归档水位：只允许裁它之前的。没压缩过的会话（upto=0）一条都不裁——
        // 宁可慢一点，也不能在用户毫不知情时删掉他的对话原文。
        val upto = wdb.rawQuery(
            "SELECT compact_upto FROM sessions WHERE id=?", arrayOf(sessionId.toString())
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        if (upto <= 0) return
        // 一次多删一些（多删 1/8 额度）避免每追加一条就删一条，把删除成本摊薄。
        val victimCount = (n - MAX_MESSAGES_PER_SESSION) + MAX_MESSAGES_PER_SESSION / 8
        val sql = "DELETE FROM messages WHERE id IN (" +
            "SELECT id FROM messages WHERE session_id=? AND id<=? ORDER BY id ASC LIMIT ?)"
        wdb.execSQL(sql, arrayOf<Any>(sessionId.toString(), upto, victimCount))
    }

    /**
     * WAL checkpoint。
     *
     * 开 WAL 后写入先进 -wal 文件，默认攒到 1000 页(约 4MB)才自动归并回主库。
     * 实测设备上 jishu.db 主库 405KB、-wal 已 420KB —— 两边一样大，
     * 说明 checkpoint 迟迟没触发，读的时候要同时翻主库和 WAL 两个文件；
     * 长时间不归并的另一个代价是崩溃恢复要重放整个 WAL。
     *
     * 在「会话切换」「App 退到后台」这类天然停顿点主动归并一次：
     * TRUNCATE 会把 WAL 直接截断到 0 字节，比 PASSIVE 更彻底。
     * 纯磁盘操作，调用方必须放 IO 线程。
     */
    fun checkpointWal() {
        runCatching {
            db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)
                .use { it.moveToFirst() }
        }
    }

    /**
     * 读取期兜底清洗。规则在 [scrubNullPlaceholders]：只认连串占位（`nullnull`、
     * `null, null, null`），不再按「出现 4 次 + 占比 5%」判定——那会把正常的判空代码、
     * 带 null 字段的 JSON 示例整段抹掉。也不再把开头的 null 无条件削掉。
     */
    private fun scrubNullTokens(s: String): String = scrubNullPlaceholders(s)

    fun loadMessages(sessionId: Long): MutableList<ChatMessage> = loadMessagesAfter(sessionId, 0L)

    /**
     * 只读 id > [afterId] 的消息（[afterId]=0 即全量）。
     *
     * 为什么要有：压缩只推进「模型侧水位线」，原文一行不删，所以历史只增不减。
     * 旧实现每轮 `SELECT * WHERE session_id=?` 全量捞再在内存里 filter，
     * 一个跑了几百轮的会话每轮都要把全部消息读出来、逐条 JSONArray.parse(tool_calls)，
     * 然后丢掉其中绝大部分。索引 `idx_msg_session(session_id, id)` 正好覆盖
     * `session_id=? AND id>?` 这个条件，过滤放到 SQL 层，读多少就用多少。
     */
    fun loadMessagesAfter(sessionId: Long, afterId: Long): MutableList<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        db.readableDatabase.rawQuery(
            """SELECT id, $MESSAGE_BODY_COLUMNS
               FROM messages WHERE session_id=? AND id>? ORDER BY id ASC""",
            arrayOf(sessionId.toString(), afterId.toString())
        ).use { c ->
            // 下标口径：0=id，其后严格对应 MESSAGE_BODY_COLUMNS 的 17 列
            // 1=role 2=content 3=reasoning 4=tool_calls 5=tool_call_id 6=tool_name
            // 7=images 8=files 9=ok 10=ms 11=reasoning_ms 12=model 13=created_at
            // 14=prompt_tokens 15=completion_tokens 16=cached_tokens 17=gen_ms
            while (c.moveToNext()) {
                val role = runCatching { Role.valueOf(c.getString(1)) }.getOrDefault(Role.USER)
                val tcRaw = c.getString(4) ?: ""
                val calls = if (tcRaw.isBlank()) emptyList() else runCatching {
                    val arr = JSONArray(tcRaw)
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        ToolCall(o.optString("id"), o.optString("name"), o.optString("arguments"))
                    }
                }.getOrDefault(emptyList())
                val imgRaw = c.getString(7) ?: ""
                val imgs = if (imgRaw.isBlank()) emptyList() else runCatching {
                    val arr = JSONArray(imgRaw)
                    (0 until arr.length()).map { arr.getString(it) }
                }.getOrDefault(emptyList())
                out += ChatMessage(
                    role = role,
                    content = scrubNullTokens(c.getString(2) ?: ""),
                    reasoning = scrubNullTokens(c.getString(3) ?: ""),
                    toolCalls = calls,
                    toolCallId = c.getString(5),
                    toolName = c.getString(6),
                    images = imgs,
                    files = runCatching {
                        val fr = c.getString(8) ?: ""
                        if (fr.isBlank()) emptyList()
                        else JSONArray(fr).let { arr ->
                            (0 until arr.length()).map { i ->
                                val o = arr.getJSONObject(i)
                                dev.jishu.agent.core.Attachment(
                                    o.optString("path"), o.optString("name"),
                                    o.optBoolean("isImage"), o.optLong("size"),
                                )
                            }
                        }
                    }.getOrDefault(emptyList()),
                    toolOk = c.getInt(9) != 0,
                    ms = c.getLong(10),
                    reasoningMs = c.getLong(11),
                    model = c.getString(12) ?: "",
                    createdAt = c.getLong(13),
                    promptTokens = c.getInt(14),
                    completionTokens = c.getInt(15),
                    cachedTokens = c.getInt(16),
                    genMs = c.getLong(17),
                    id = c.getLong(0),
                )
            }
        }
        // 读出来的历史里可能有「assistant 带 tool_calls 但 tool 结果丢失」的残缺记录（进程被杀/中断），
        // 这类记录会让整段会话永久 400，加载时就清掉
        return sanitizeHistory(out).toMutableList()
    }

    /**
     * 发给模型的上下文：压缩摘要头（若有）+ 水位线之后的原文。
     *
     * 与 [loadMessages] 的分工是这个改动的核心——
     * [loadMessages] 给界面和导出用，永远返回全部原文，一条不少；
     * 这里给模型用，只返回水位线之后的部分。两者读同一张表、从不删数据，
     * 所以「历史被压缩」不再等于「历史消失」。
     *
     * @param upto 已归档的最后一条消息 id（sessions.compact_upto）。0 表示从未压缩。
     * @param digest 归档部分的结构化摘要，非空时作为上下文第一条 SYSTEM 注入。
     */
    fun loadContextMessages(sessionId: Long, upto: Long, digest: String): MutableList<ChatMessage> {
        // 水位线以下的原文不进模型上下文，直接在 SQL 层用 id>upto 过滤掉，
        // 不再「全量读 + 内存 filter」（长会话下这一步决定每轮开头要等多久）。
        val kept = if (upto <= 0) loadMessages(sessionId) else loadMessagesAfter(sessionId, upto)
        if (digest.isBlank()) return kept
        // 摘要头没有 id（不落库），所以它不会被当成水位线锚点
        return (mutableListOf(ChatMessage(Role.SYSTEM, digest)) + kept).toMutableList()
    }

    /** 读会话的压缩水位线与摘要；老库/未压缩会话返回 (0, "") */
    fun compactState(sessionId: Long): Pair<Long, String> {
        db.readableDatabase.rawQuery(
            "SELECT compact_upto, compact_digest FROM sessions WHERE id=?",
            arrayOf(sessionId.toString())
        ).use { c ->
            if (c.moveToNext()) return c.getLong(0) to (c.getString(1) ?: "")
        }
        return 0L to ""
    }

    /**
     * 会话内消息检索（conversation_history 工具用）。
     *
     * 为什么要有：压缩只是推进模型侧水位线，原文一条不删，但模型看不见被归档的部分；
     * 长任务里要回头核对「那句话原话是怎么说的」「那次报错的确切内容」时就抓瞎。
     *
     * FTS 优先（trigram 分词，对中文友好），不可用时回退 LIKE。
     * @return 命中列表（消息序号从 1 起，按序号升序），最多 [limit] 条
     */
    fun searchMessagesInSession(sessionId: Long, query: String, limit: Int = 20): List<Pair<Int, ChatMessage>> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Int, ChatMessage>>()
        val kw = "%$q%"
        val cols = MESSAGE_BODY_COLUMNS
        // FTS5 trigram 要求查询至少 3 个字符；短查询直接走 LIKE，避免 MATCH 报错
        if (Db.ftsAvailable && q.length >= 3) {
            val ok = runCatching {
                db.readableDatabase.rawQuery(
                    """SELECT m.id, m.$cols,
                              (SELECT COUNT(*) FROM messages m2
                                 WHERE m2.session_id = m.session_id AND m2.id <= m.id) AS ord
                       FROM messages m
                       WHERE m.session_id=? AND m.id IN
                         (SELECT rowid FROM messages_fts WHERE messages_fts MATCH ?)
                       ORDER BY m.id ASC LIMIT ?""",
                    arrayOf(sessionId.toString(), "\"" + q.replace("\"", "\"\"") + "\"", limit.toString())
                ).use { c -> collectRows(c, out) }
            }.isSuccess
            if (ok) return out
            out.clear()
        }
        db.readableDatabase.rawQuery(
            """SELECT id, $cols,
                      (SELECT COUNT(*) FROM messages m2
                         WHERE m2.session_id = messages.session_id AND m2.id <= messages.id) AS ord
               FROM messages
               WHERE session_id=? AND (content LIKE ? OR reasoning LIKE ?)
               ORDER BY id ASC LIMIT ?""",
            arrayOf(sessionId.toString(), kw, kw, limit.toString())
        ).use { c -> collectRows(c, out) }
        return out
    }

    /**
     * 上面的共用行映射：把游标读成 (会话内序号, ChatMessage)。
     * 最后一列 ord 是 SQL 里用子查询算出来的真序号（1 起），不是命中顺序——
     * 序号要能直接拿去 [messageAtOrdinal] 展开整条消息，必须从 1 数而不是从命中数。
     */
    private fun collectRows(
        c: android.database.Cursor,
        out: MutableList<Pair<Int, ChatMessage>>,
    ) {
        while (c.moveToNext()) {
            val role = runCatching { Role.valueOf(c.getString(1)) }.getOrDefault(Role.USER)
            val msg = ChatMessage(
                role = role,
                content = scrubNullTokens(c.getString(2) ?: ""),
                reasoning = scrubNullTokens(c.getString(3) ?: ""),
                toolName = c.getString(6),
                toolOk = c.getInt(9) != 0,
                id = c.getLong(0),
            )
            val ord = c.getInt(18)   // 0=id, 1..17=MESSAGE_BODY_COLUMNS, 18=ord
            out.add(ord to msg)
        }
    }

    /** 会话里的消息总数（给「第 N 条 / 共 M 条」定位用）。 */
    fun countMessages(sessionId: Long): Int =
        db.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM messages WHERE session_id=?", arrayOf(sessionId.toString())
        ).use { c -> if (c.moveToNext()) c.getInt(0) else 0 }

    /** 按会话内序号（1 起）取一条消息，越界返回 null。 */
    fun messageAtOrdinal(sessionId: Long, ordinal: Int): ChatMessage? {
        if (ordinal <= 0) return null
        db.readableDatabase.rawQuery(
            """SELECT id, $MESSAGE_BODY_COLUMNS FROM messages
               WHERE session_id=? ORDER BY id ASC LIMIT 1 OFFSET ?""",
            arrayOf(sessionId.toString(), (ordinal - 1).toString())
        ).use { c ->
            if (!c.moveToNext()) return null
            val role = runCatching { Role.valueOf(c.getString(1)) }.getOrDefault(Role.USER)
            return ChatMessage(
                role = role,
                content = scrubNullTokens(c.getString(2) ?: ""),
                reasoning = scrubNullTokens(c.getString(3) ?: ""),
                toolName = c.getString(6),
                toolOk = c.getInt(9) != 0,
                id = c.getLong(0),
            )
        }
    }

    /** 推进压缩水位线：原文一行不删，只记录「模型侧从哪条之后开始看」 */
    fun setCompactState(sessionId: Long, upto: Long, digest: String) {
        db.writableDatabase.update(
            "sessions",
            ContentValues().apply {
                put("compact_upto", upto)
                put("compact_digest", digest)
            },
            "id=?", arrayOf(sessionId.toString())
        )
    }


    /**
     * 一版回答（「多版回答」表里的一行）。
     *
     * 没有「哪版是当前版」的字段：表里存的**永远只是备选版**，当前版住在 messages 表
     * 那张 assistant 行里。总版数 = 表里条数 + 1，当前是第几版按 createdAt 排出来。
     * （原来有个 active 列，但从头到尾没人写过 1，也无人读它的语义 —— 删了。）
     */
    data class AnswerVariant(
        val id: Long,
        val content: String,
        val reasoning: String,
        val model: String,
        val createdAt: Long,
    )

    /**
     * 多版回答读写。
     *
     * 键用**提问消息的 DB 主键**（[userMsgId]），不用「第几条提问」这种序号：
     * 序号会被「删掉中间一条消息」「裁剪最老的归档消息」整体顶偏，
     * 顶偏之后版本就挂到别的轮次去了；主键只增不减，跨裁剪稳定。
     *
     * 口径：表里存的是**备选版**（不是当前版）；当前版住在 messages 那张 assistant 行里。
     * 所以切版本 = 把当前版塞进备选表、把目标版写回 messages 行 ——
     * 「模型上下文只读 messages」这条不变量保持不变，切到哪版就从哪版续聊。
     *
     * @param createdAt 这一版**原本**的落库时间：不能填 now()，否则版本按创建时间排序时
     *        老版本全跑到后面去了（切上一版/下一版会乱序）。
     */
    fun addAnswerVariant(
        sessionId: Long,
        userMsgId: Long,
        content: String,
        reasoning: String,
        model: String,
        createdAt: Long = System.currentTimeMillis(),
    ): Long {
        if (userMsgId <= 0) return -1L
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.execSQL(
                """INSERT INTO answer_variants(session_id, user_msg_id, content, reasoning, model, created_at)
                   VALUES(?,?,?,?,?,?)""",
                arrayOf<Any>(sessionId, userMsgId, content, reasoning, model, createdAt)
            )
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        return db.readableDatabase.rawQuery(
            "SELECT MAX(id) FROM answer_variants WHERE session_id=? AND user_msg_id=?",
            arrayOf(sessionId.toString(), userMsgId.toString())
        ).use { c -> if (c.moveToNext()) c.getLong(0) else -1L }
    }

    /**
     * 整会话的备选版**创建时间**（提问消息 id → 时间列表）。
     *
     * 只取这两列：算「第几版 / 共几版」只需要时间，
     * 而 content / reasoning 是几千字的大文本 —— 每次重算把整表正文读一遍纯属浪费
     * （这个方法会在每次版本变化时被调，长会话里一读就是几十 KB）。
     */
    fun variantTimes(sessionId: Long): Map<Long, List<Long>> {
        val out = HashMap<Long, MutableList<Long>>()
        db.readableDatabase.rawQuery(
            """SELECT user_msg_id, created_at FROM answer_variants
               WHERE session_id=? ORDER BY created_at ASC, id ASC""",
            arrayOf(sessionId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.getOrPut(c.getLong(0)) { ArrayList() }.add(c.getLong(1))
            }
        }
        return out
    }

    /**
     * 删掉某条提问**之后**的全部消息（保留该提问本身）。
     *
     * 与 [deleteFromUserAt] 的区别：那个连提问一起删（重新编辑要改措辞），
     * 这个保留提问只清答案 —— 重答用，模型看到的历史正好停在这句提问上。
     *
     * 用提问消息主键定位而不是序号：界面下标与库里的序号口径不同（混着本地提示行），
     * 主键是唯一不会错位的锚点。
     */
    fun deleteAfterUserMsg(sessionId: Long, userMsgId: Long): Int {
        if (userMsgId <= 0) return 0
        return db.writableDatabase.delete(
            "messages", "session_id=? AND id>?", arrayOf(sessionId.toString(), userMsgId.toString())
        )
    }

    /**
     * 切版本：在当前版与某个备选版之间**交换**。
     *
     * 口径：备选表里永远存「不是当前版」的那些版本，当前版住在 messages 表那张
     * assistant 行里。所以切一次 = 把备选行删掉 + 把当前版插成新备选行 + 把目标版
     * 的内容写回 messages 行。这样「模型上下文只读 messages」这条不变量保持不变，
     * 切到哪版就从哪版续聊。
     *
     * @param delta +1 下一版 / -1 上一版
     * @return 切到的那个版本（调用方据此更新界面）；越界或没得切返回 null
     */
    fun switchVariant(
        sessionId: Long,
        userMsgId: Long,
        messageId: Long,
        curContent: String,
        curReasoning: String,
        curModel: String,
        curCreatedAt: Long,
        delta: Int,
    ): AnswerVariant? {
        if (delta == 0 || userMsgId <= 0) return null
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            val others = ArrayList<AnswerVariant>()
            w.rawQuery(
                """SELECT id, content, reasoning, model, created_at FROM answer_variants
                   WHERE session_id=? AND user_msg_id=? ORDER BY created_at ASC, id ASC""",
                arrayOf(sessionId.toString(), userMsgId.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    others.add(
                        AnswerVariant(
                            c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "",
                            c.getString(3) ?: "", c.getLong(4),
                        )
                    )
                }
            }
            // 把当前版按时间插进序列，得到完整版本序列
            val seq = ArrayList<AnswerVariant>(others)
            val curVariant = AnswerVariant(-1L, curContent, curReasoning, curModel, curCreatedAt)
            val curPos = seq.indexOfFirst { it.createdAt > curCreatedAt }
                .let { if (it < 0) seq.size else it }
            seq.add(curPos, curVariant)

            val targetPos = curPos + delta
            if (targetPos < 0 || targetPos >= seq.size) {
                // 直接 return：收尾交给 finally 里的 endTransaction，
                // 这里再调一次会抛 IllegalStateException（同一事务结束两遍）
                return null
            }
            val target = seq[targetPos]
            // 删掉目标备选行 + 把当前版变成新的备选行（时间用原时间，序号不乱）
            w.execSQL("DELETE FROM answer_variants WHERE id=?", arrayOf(target.id))
            w.execSQL(
                """INSERT INTO answer_variants(session_id, user_msg_id, content, reasoning, model, created_at)
                   VALUES(?,?,?,?,?,?)""",
                arrayOf<Any>(sessionId, userMsgId, curContent, curReasoning, curModel, curCreatedAt)
            )
            // 目标版内容写回 messages 行：模型下一轮读到的就是这一版。
            // created_at 也必须换回目标版的时间——版本位置是按创建时间算出来的，
            // 只换内容不换时间的话，「第几版 / 共几版」会一直停在切之前那个位置。
            if (messageId > 0) {
                w.update(
                    "messages",
                    ContentValues().apply {
                        put("content", target.content)
                        put("reasoning", target.reasoning)
                        put("model", target.model)
                        put("created_at", target.createdAt)
                    },
                    "id=?", arrayOf(messageId.toString())
                )
            }
            w.setTransactionSuccessful()
            return target
        } finally {
            w.endTransaction()
        }
    }

    /**
     * 删除「最后一条真实用户输入」及其之后的全部消息，用于「重新编辑重发」。
     *
     * 不能用内存里的下标直接映射：引擎在截图后会往会话里插一条 USER 角色的画面快照，
     * 出错时界面也可能多出 DB 里没有的提示条目，两边条数并不严格对齐。
     * 因此从 DB 末尾往回找第一条 role=user 且不是画面快照的记录作为锚点。
     *
     * @return 实际删除的行数
     */
    fun deleteFromLastUserInput(sessionId: Long): Int {
        val w = db.writableDatabase
        var anchor = -1L
        // 两类注入消息都要排除：截图说明、以及生图/生视频产物说明（「这是刚才生成的图片…」）。
        // 漏掉后者时，最后一条「用户输入」会命中那条产物说明，重答会把说明当成提问发出去。
        w.rawQuery(
            """SELECT id FROM messages
               WHERE session_id=? AND UPPER(role)='USER'
                 AND content NOT LIKE '%截取的屏幕画面%'
                 AND content NOT LIKE '%刚才生成的%'
               ORDER BY id DESC LIMIT 1""",
            arrayOf(sessionId.toString())
        ).use { c -> if (c.moveToNext()) anchor = c.getLong(0) }
        if (anchor < 0) return 0
        return w.delete("messages", "session_id=? AND id>=?", arrayOf(sessionId.toString(), anchor.toString()))
    }

    /**
     * 删除第 [ordinal] 条（0 起）用户消息及其之后的全部消息，用于「重新编辑」任意一条历史提问。
     *
     * deleteFromLastUserInput 只认最后一条，对中间那条会出问题：界面已经把这之后的都删了，
     * DB 却只砍掉末尾，重发后历史里会冒出重复的旧问答。这里按序号定位，与界面完全对齐。
     *
     * @return 实际删除的行数
     */
    fun deleteFromUserAt(sessionId: Long, ordinal: Int): Int {
        if (ordinal < 0) return 0
        val anchor = userMessageAnchorId(sessionId, ordinal)
        if (anchor < 0) return 0
        val n = db.writableDatabase.delete(
            "messages", "session_id=? AND id>=?", arrayOf(sessionId.toString(), anchor.toString())
        )
        pruneOrphanVariants(sessionId)
        return n
    }

    /**
     * 清掉「提问已经不在了」的备选回答行。
     *
     * 删消息（单条删除 / 重新编辑 / 撤回）之后，那条提问的多版记录还留在 answer_variants 里：
     * 那是挂在主键上的孤儿数据。虽然主键只增不减、不会复用到别的提问上（不会串台），
     * 但表会一直涨，而且行数多了 variantTimes 每次都要多扫一遍。
     * 一条 SQL 解决，调用点不必各自记得该删哪几条。
     */
    private fun pruneOrphanVariants(sessionId: Long) {
        runCatching {
            db.writableDatabase.execSQL(
                """DELETE FROM answer_variants
                   WHERE session_id=? AND user_msg_id NOT IN
                     (SELECT id FROM messages WHERE session_id=?)""",
                arrayOf(sessionId, sessionId)
            )
        }
    }

    /**
     * 按 0 起算的序号取用户消息的行 id，取不到返回 -1。
     *
     * 口径必须和界面一致。界面现在**不渲染**引擎注入的看图消息（截图说明、
     * 生图产物说明，见 AppState.toUiMessage），所以这里也必须一并排除，
     * 否则序号会整体错位：界面上第 3 条提问，库里因为夹着两条注入消息而数成第 4 条，
     * 表现就是「删除删错了位置」或「删了之后历史里还留着旧问答」。
     *
     * 早先这两处各内联一份游标循环，口径一不一致就出这种极难排查的错，现已合并到一处。
     */
    private fun userMessageAnchorId(sessionId: Long, ordinal: Int): Long =
        userMessageIdAt(sessionId, ordinal).takeIf { it > 0 } ?: -1

    /**
     * 按 0 起算的序号取用户消息主键；取不到返回 0。
     *
     * 公开版：界面里刚发出去的那条用户气泡 dbId 是 0（只有 reload 从库里读才带主键），
     * 而重答/切版本都要用主键定位，所以调用方在 dbId=0 时用它回查一次。
     * 序号口径与 [userMessageAnchorId] 完全一致（同样排除两类注入消息）。
     */
    fun userMessageIdAt(sessionId: Long, ordinal: Int): Long {
        if (ordinal < 0) return 0L
        db.readableDatabase.rawQuery(
            """SELECT id FROM messages
               WHERE session_id=? AND UPPER(role)='USER'
                 AND content NOT LIKE '%截取的屏幕画面%'
                 AND content NOT LIKE '%刚才生成的%'
               ORDER BY id ASC""",
            arrayOf(sessionId.toString())
        ).use { c ->
            var i = 0
            while (c.moveToNext()) {
                if (i == ordinal) return c.getLong(0)
                i++
            }
        }
        return 0L
    }

    /**
     * 按主键删除单条消息（不级联），用于消息气泡下的「删除」。
     *
     * 早先是按「界面下标」在库里重数一遍（旧方法 deleteMessageAt），但那套口径很脆：
     * 界面里混着不落库的本地行（note 提示、出错行、流式占位），只要中间多一条就整体错位，
     * 表现是「点删除，删掉的却是相邻那条问答」。主键由 SQLite 只增不减、跨轮次稳定，
     * 用它定位不需要任何口径约定，也就不存在界面与 DB 两边对不上的可能。
     *
     * @return 实际删除的行数（0 表示该 id 不存在或不属于此会话）
     */
    fun deleteMessageById(sessionId: Long, id: Long): Int {
        if (id <= 0) return 0
        val n = db.writableDatabase.delete(
            "messages",
            "session_id=? AND id=?",
            arrayOf(sessionId.toString(), id.toString())
        )
        // 删掉的若是一条提问，它的备选回答也跟着失效（孤儿行），顺手清掉
        pruneOrphanVariants(sessionId)
        return n
    }

    fun replaceMessages(sessionId: Long, messages: List<ChatMessage>) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.delete("messages", "session_id=?", arrayOf(sessionId.toString()))
            messages.forEach { appendMessage(sessionId, it) }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    /**
     * 备份导入：按原始 id 插入会话及其全部消息。
     * 调用方需保证 id 不存在（主键冲突会抛 SQLiteConstraintException）。
     * 与 appendMessage 的区别：不 touchSession、created_at 用备份里的时间，保持历史原序。
     */
    fun importSession(
        id: Long,
        title: String,
        updatedAt: Long,
        messages: List<ChatMessage>,
        /** 会话绑定的模型档案 id；老备份没有这个字段，传空串 = 跟随全局 */
        modelProfile: String = "",
    ) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.insert("sessions", null, ContentValues().apply {
                put("id", id)
                put("title", title)
                put("created_at", updatedAt)
                put("updated_at", updatedAt)
                put("model_profile", modelProfile)
            })
            messages.forEach { m ->
                w.insert("messages", null, messageValues(id, m, updatedAt))
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    // ---- checkpoints ----

    fun addCheckpoint(sessionId: Long, path: String, backup: String, existed: Boolean) {
        val cv = ContentValues().apply {
            put("session_id", sessionId)
            put("path", path)
            put("backup", backup)
            put("existed", if (existed) 1 else 0)
            put("created_at", System.currentTimeMillis())
        }
        db.writableDatabase.insert("checkpoints", null, cv)
    }

    /** 最近一个检查点批次的时间戳；没有检查点或查库异常时返回 null。 */
    private fun lastCheckpointTs(sessionId: Long): Long? = db.readableDatabase.rawQuery(
        "SELECT created_at FROM checkpoints WHERE session_id=? ORDER BY id DESC LIMIT 1",
        arrayOf(sessionId.toString())
    ).use { if (it.moveToFirst()) it.getLong(0) else null }

    /** 最近一次写入批次的检查点（同一毫秒窗口内的记录视为一批） */
    fun lastCheckpointBatch(sessionId: Long): List<Triple<String, String, Boolean>> {
        val lastTs = lastCheckpointTs(sessionId) ?: return emptyList()
        val out = mutableListOf<Triple<String, String, Boolean>>()
        db.readableDatabase.rawQuery(
            "SELECT path, backup, existed FROM checkpoints WHERE session_id=? AND created_at=? ORDER BY id DESC",
            arrayOf(sessionId.toString(), lastTs.toString())
        ).use { c ->
            while (c.moveToNext()) out += Triple(c.getString(0), c.getString(1), c.getInt(2) == 1)
        }
        return out
    }

    fun deleteCheckpointBatch(sessionId: Long) {
        val lastTs = lastCheckpointTs(sessionId) ?: return
        db.writableDatabase.delete(
            "checkpoints", "session_id=? AND created_at=?",
            arrayOf(sessionId.toString(), lastTs.toString())
        )
    }

    // ---------------- 会话任务（todo） ----------------

    fun createTask(sessionId: Long, title: String, steps: List<String>): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("session_id", sessionId)
            put("title", title.trim().ifBlank { "未命名任务" }.take(60))
            put("steps", TaskLogic.encodeSteps(steps.map { TaskStep(it) }))
            put("created_at", now)
            put("updated_at", now)
        }
        return db.writableDatabase.insert("tasks", null, cv)
    }

    fun listTasks(sessionId: Long): List<TaskItem> {
        val out = mutableListOf<TaskItem>()
        db.readableDatabase.rawQuery(
            "SELECT id, title, steps, created_at, updated_at FROM tasks WHERE session_id=? ORDER BY id",
            arrayOf(sessionId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += TaskItem(
                    id = c.getLong(0),
                    title = c.getString(1),
                    steps = TaskLogic.decodeSteps(c.getString(2)),
                    createdAt = c.getLong(3),
                    updatedAt = c.getLong(4),
                )
            }
        }
        return out
    }

    /** 最近创建的任务；UI 卡片与工具回显都用它 */
    fun latestTask(sessionId: Long): TaskItem? = listTasks(sessionId).lastOrNull()

    fun updateTaskSteps(taskId: Long, steps: List<TaskStep>) {
        val cv = ContentValues().apply {
            put("steps", TaskLogic.encodeSteps(steps))
            put("updated_at", System.currentTimeMillis())
        }
        db.writableDatabase.update("tasks", cv, "id=?", arrayOf(taskId.toString()))
    }

    fun deleteTask(taskId: Long) {
        db.writableDatabase.delete("tasks", "id=?", arrayOf(taskId.toString()))
    }

    /**
     * 一键清空本会话的历史任务：只删「每一步都有结论」的（完成或失败），
     * 未完成的、只有标题没步骤的任务一律留着——那些还是用户待办的事，误删代价高。
     * 按 finished 判定必须在 Kotlin 侧算：steps 是编码后的单列文本，SQL 里判断不了。
     */
    fun deleteFinishedTasks(sessionId: Long): Int {
        val ids = listTasks(sessionId).filter { it.finished }.map { it.id }
        if (ids.isEmpty()) return 0
        val placeholders = ids.joinToString(",") { "?" }
        return db.writableDatabase.delete(
            "tasks", "id IN ($placeholders)", ids.map { it.toString() }.toTypedArray()
        )
    }

    // ---------------- 每会话模型绑定 ----------------

    /** 会话绑定的模型档案 id；空串表示「跟随全局当前档案」。 */
    fun sessionModel(sessionId: Long): String = sessionBindings(sessionId).modelProfile

    fun setSessionModel(sessionId: Long, profileId: String) {
        val cv = ContentValues().apply { put("model_profile", profileId) }
        db.writableDatabase.update("sessions", cv, "id=?", arrayOf(sessionId.toString()))
    }

    // ---------------- 会话级用量 ----------------

    /**
     * 累加一个会话的用量。不做「读出来再写回去」。
     *
     * 为什么必须原子累加：团队模式下多个子 Agent 并行跑，且同一会话内也可能有并发写入。
     * 先读后写会丢计数，这正是全局账本原先的毛病，新表不能重复同一个错误。
     *
     * 为什么不用 `ON CONFLICT DO UPDATE`（那是最简洁的写法）：
     * upsert 语法要 SQLite 3.24+，而本项目 minSdk 26 = Android 8.0，
     * 它自带 SQLite 3.18；Android 9 是 3.22。在那些机器上这条语句会抛 SQLiteException
     * ——本机跑 Android 15 完全看不出来，等于给自己埋一颗只在老机型炸的雷。
     * 改成「INSERT OR IGNORE 建行 + UPDATE 累加」两条，放进同一事务，语义等价且全版本可用。
     */
    fun addSessionUsage(sessionId: Long, promptTokens: Long, completionTokens: Long, cachedTokens: Long) {
        if (sessionId <= 0L) return
        val now = System.currentTimeMillis()
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            // 第一次记这个会话：只建行、值全 0，真正的累加交给下面的 UPDATE，
            // 这样两条路径共用同一套加法，不会一份数据两处算法
            w.execSQL(
                "INSERT OR IGNORE INTO session_usage(session_id, prompt_tokens, completion_tokens, cached_tokens, requests, updated_at) VALUES(?,0,0,0,0,?)",
                arrayOf(sessionId, now)
            )
            w.execSQL(
                """UPDATE session_usage SET
                     prompt_tokens     = prompt_tokens     + ?,
                     completion_tokens = completion_tokens + ?,
                     cached_tokens     = cached_tokens     + ?,
                     requests          = requests          + 1,
                     updated_at        = ?
                   WHERE session_id = ?""",
                arrayOf(promptTokens, completionTokens, cachedTokens, now, sessionId)
            )
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    /** 读一个会话的累计用量；没有记录返回全 0（= 这个会话还没花过 token）。 */
    fun sessionUsage(sessionId: Long): SessionUsage {
        if (sessionId <= 0L) return SessionUsage()
        db.readableDatabase.rawQuery(
            "SELECT prompt_tokens, completion_tokens, cached_tokens, requests FROM session_usage WHERE session_id=?",
            arrayOf(sessionId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return SessionUsage(
                    promptTokens = c.getLong(0),
                    completionTokens = c.getLong(1),
                    cachedTokens = c.getLong(2),
                    requests = c.getLong(3),
                )
            }
        }
        return SessionUsage()
    }

    /**
     * 档案被删除后清理指向它的会话绑定，返回受影响的会话数。
     *
     * 绑定列可能是纯 `id` 或 `id|model`（见 core.encodeSessionBinding），两种都要清。
     * LIKE 的 `_` 是单字符通配，档案 id 里恰好有下划线（`m_xxxxxxxx`）——必须 ESCAPE，
     * 否则 `m_a` 会匹配到 `mx a` 之类不相干的串。
     *
     * 不清理的话这些会话会留着悬空 id：引擎的 profileFor 读不到档案就静默回落全局，
     * 会话列表却仍显示一个已不存在模型名——用户看不出自己其实被换了模型。
     * 清成空串等于回到「跟随全局」，语义最接近用户删除档案时的预期。
     */
    fun clearModelBinding(profileId: String): Int {
        if (profileId.isBlank()) return 0
        return db.writableDatabase.update(
            "sessions",
            ContentValues().apply { put("model_profile", "") },
            "model_profile = ? OR model_profile LIKE ? ESCAPE '\\'",
            arrayOf(profileId, escapeLike(profileId) + "|%")
        )
    }

    private fun escapeLike(s: String): String = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    // ---------------- 分支会话 ----------------

    /**
     * 从第 [upToUserOrdinal] 条用户消息处开一个分支：把该消息**之前**的历史复制进一个新会话。
     *
     * 与 deleteFromUserAt 的区别：那个是「删掉这段重来」（原会话被破坏），
     * 这个是「另起一条路」（原会话完整保留）。用户想比较两种问法时，只能靠后者。
     *
     * @param upToUserOrdinal 0 起算的用户消息序号；负数表示复制全部历史
     * @param includeAnchor true = 连这条用户消息一起复制（新会话里这条提问还在，
     *        可以直接改问法重发）；false = 只复制它之前的历史（旧行为）
     * @return 新会话 id；定位失败时返回 -1
     */
    fun forkSession(sessionId: Long, upToUserOrdinal: Int, includeAnchor: Boolean = false): Long {
        var anchorId = Long.MAX_VALUE
        if (upToUserOrdinal >= 0) {
            anchorId = userMessageAnchorId(sessionId, upToUserOrdinal)
            if (anchorId < 0) return -1
            // includeAnchor：把这条用户消息本身也复制过去 → 锚点取它之后的第一条 id
            if (includeAnchor) anchorId = anchorId + 1
        }

        val oldTitle = listSessions().firstOrNull { it.id == sessionId }?.title ?: "会话"
        val newId = createSession("$oldTitle · 分支".take(40))

        // 整段复制放在一个事务里：中途失败时不能留下半个分支会话
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            // 列清单与 loadMessages 共用一份常量，避免两处顺序漂移导致复制出错位数据
            val cols = MESSAGE_BODY_COLUMNS
            // 旧消息 id → 新消息 id 映射，只为把「多版回答」也搬过去（见下面的 answer_variants 段）
            val idMap = HashMap<Long, Long>()
            // 复用写连接读：事务内的读写走同一连接，口径一致
            // （原先用 readableDatabase，是另一个连接，事务快照与读取可能不同步）
            w.rawQuery(
                "SELECT id, $cols FROM messages WHERE session_id=? AND id<? ORDER BY id ASC",
                arrayOf(sessionId.toString(), anchorId.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    // 0=id，1..17=MESSAGE_BODY_COLUMNS（与 loadMessagesAfter 同一口径）
                    val oldId = c.getLong(0)
                    val cv = ContentValues().apply {
                        put("session_id", newId)
                        put("role", c.getString(1))
                        put("content", c.getString(2))
                        put("reasoning", c.getString(3))
                        put("tool_calls", c.getString(4))
                        put("tool_call_id", c.getString(5))
                        put("tool_name", c.getString(6))
                        put("images", c.getString(7))
                        // 附件列别漏：漏了会让分支会话里的图片/文件全部失效
                        put("files", c.getString(8))
                        put("ok", c.getInt(9))
                        put("ms", c.getLong(10))
                        put("reasoning_ms", c.getLong(11))
                        // v16 追加的两列：模型名与原始时间。时间沿用原值而不是 now()，
                        // 否则分支里整段历史的时间都变成「分叉那一刻」，时间线全是同一分钟。
                        put("model", c.getString(12))
                        // v18 追加的用量列：分支会话里每条回复的 token / 速度也要跟着搬
                        put("prompt_tokens", c.getInt(14))
                        put("completion_tokens", c.getInt(15))
                        put("cached_tokens", c.getInt(16))
                        put("gen_ms", c.getLong(17))
                        put("created_at", c.getLong(13))
                    }
                    val newRowId = w.insert("messages", null, cv)
                    if (newRowId > 0) idMap[oldId] = newRowId
                }
            }
            /*
             * 多版回答也要一起搬过去。
             *
             * 不搬的后果：在原会话里能看到「‹ 1/2 ›」版本条，分叉出来那一条却没有，
             * 用户从分叉会话切不回去 —— 两个入口做的是同一件事（对比不同答法），
             * 行为必须一致。备选版挂在提问消息主键上，所以按 idMap 换成新会话的提问主键。
             */
            if (idMap.isNotEmpty()) {
                w.rawQuery(
                    "SELECT user_msg_id, content, reasoning, model, created_at FROM answer_variants WHERE session_id=?",
                    arrayOf(sessionId.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        val newUserMsgId = idMap[c.getLong(0)] ?: continue
                        w.execSQL(
                            """INSERT INTO answer_variants(session_id, user_msg_id, content, reasoning, model, created_at)
                               VALUES(?,?,?,?,?,?)""",
                            arrayOf<Any>(
                                newId, newUserMsgId, c.getString(1) ?: "", c.getString(2) ?: "",
                                c.getString(3) ?: "", c.getLong(4),
                            )
                        )
                    }
                }
            }
            // 分支沿用原会话的模型绑定与角色绑定，否则换个问法就可能悄悄换了模型/人格
            val prof = sessionModel(sessionId)
            val roleId = sessionCharacter(sessionId)
            if (prof.isNotBlank() || roleId.isNotBlank()) {
                w.update(
                    "sessions",
                    ContentValues().apply {
                        if (prof.isNotBlank()) put("model_profile", prof)
                        if (roleId.isNotBlank()) put("character_id", roleId)
                    },
                    "id=?",
                    arrayOf(newId.toString())
                )
            }
            w.setTransactionSuccessful()
        } catch (e: Exception) {
            w.endTransaction()
            deleteSession(newId)
            return -1
        }
        w.endTransaction()
        return newId
    }

    // ---------------- 历史脏数据一次性回写 ----------------

    /**
     * 把历史上被「空值占位串」污染的正文/思考就地改掉，返回修好的行数。
     *
     * 为什么需要写回：读取时清洗（[loadMessages] 里的 scrubNullTokens）只能保证「看到的是干净的」，
     * 数据库里仍是脏的 —— 每次打开会话都要重新算一遍，导出、搜索、注入上下文也各自要防一遍。
     * 一次性把库里改干净，之后所有读取路径都不用再依赖运行时兜底。
     *
     * 只在启动时跑一次（由调用方用标记位控制），避免每次冷启动全表扫描。
     */
    fun scrubLegacyNulls(): Int {
        // 只扫不写。
        //
        // 这里以前会把清洗后的正文用 w.update 写回数据库：判定一旦错，用户的历史原文
        // 就永久没了，而且没有备份、也没有第二次机会（legacyScrubDone 只跑一次）。
        // 判定本身也确实是错的——4 行判空代码、带 null 字段的 JSON 示例都会被整段抹掉。
        //
        // 现在两处都改了：判定只认连串占位（见 [scrubNullPlaceholders]），
        // 清洗只发生在读取期（[loadMessages]），库里原文一行不动。
        // 代价是每次打开会话多跑一次正则，实测可以忽略。
        var suspected = 0
        db.readableDatabase.rawQuery(
            "SELECT content FROM messages WHERE content LIKE '%null%' OR reasoning LIKE '%null%'",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val s = c.getString(0) ?: ""
                if (scrubNullTokens(s) != s) suspected++
            }
        }
        if (suspected > 0) {
            dev.jishu.agent.core.EngineLog.log(
                "repo",
                "legacy null placeholders in $suspected msg(s): cleaned on read, DB untouched"
            )
        }
        return 0
    }
}
