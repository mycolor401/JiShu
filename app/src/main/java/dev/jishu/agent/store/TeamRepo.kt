package dev.jishu.agent.store

import android.content.ContentValues

/**
 * 多 Agent 团队任务（CodeForge 移植）。
 *
 * 一个任务 = 一个子 Agent 在独立 git 分支 + worktree 里干一件活。
 * 状态机：PENDING(排队/待跑) → RUNNING(跑着) → REVIEWED(跑完待主对话审查)
 *         RUNNING → FAILED(回退次数用尽) / STOPPED(用户手动停)
 *         REVIEWED → MERGED(主对话审查通过合并) / 回退成 PENDING(打回重做，retries+1)
 */
data class TeamTask(
    val id: String,
    val sessionId: Long,
    val projectDir: String = "",
    val title: String,
    val instruction: String = "",
    /** 任务类型：CODE=写代码/重构 TEST=测试 DOCS=文档 RESEARCH=调研。决定模型分档。 */
    val type: String = TYPE_CODE,
    val status: String = STATUS_PENDING,
    /** 子 Agent 的独立分支名（形如 team/<taskId>）。 */
    val branch: String = "",
    /** 子 Agent 的 worktree 工作目录（项目外或项目内 .team-worktrees 下）。 */
    val workdir: String = "",
    /**
     * 生效的模型绑定串（`档案 id` 或 `档案 id|子模型名`，见 core.encodeSessionBinding）。
     * 派遣时按分档解析，派遣确认里可单任务手改；空 = 回退主对话当前模型。
     *
     * 存绑定串而不是裸档案 id：分档要能选到档案下的某个子模型，
     * 引擎侧 resolveSessionProfile 早已支持解析 `id|model`，这里顺着同一条通路走。
     */
    val modelId: String = "",
    /** 绑定的专家角色 id（子 Agent 带人设干活）；空=无身份的工程师。 */
    val characterId: String = "",
    /** 已回退（重试）次数，上限取 prefs.teamMaxRetries。 */
    val retries: Int = 0,
    /** 结果摘要 / 产出报告路径。 */
    val result: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val TYPE_CODE = "CODE"
        const val TYPE_TEST = "TEST"
        const val TYPE_DOCS = "DOCS"
        const val TYPE_RESEARCH = "RESEARCH"

        const val STATUS_PENDING = "PENDING"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_REVIEWED = "REVIEWED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_MERGED = "MERGED"
        const val STATUS_STOPPED = "STOPPED"
    }
}

/**
 * 团队任务持久化。与 SessionRepo 共用同一个 Db（同库多表，WAL 下读写不互阻）。
 */
class TeamRepo internal constructor(db: Db) {
    // WAL 模式下 writableDatabase 实例同样可读；团队任务表与会话表同库，读写互不阻塞
    private val db: android.database.sqlite.SQLiteDatabase = db.writableDatabase

    fun insert(t: TeamTask) {
        val cv = ContentValues().apply {
            put("id", t.id)
            put("session_id", t.sessionId)
            put("project_dir", t.projectDir)
            put("title", t.title)
            put("instruction", t.instruction)
            put("type", t.type)
            put("status", t.status)
            put("branch", t.branch)
            put("workdir", t.workdir)
            put("model_id", t.modelId)
            put("character_id", t.characterId)
            put("retries", t.retries)
            put("result", t.result)
            put("created_at", t.createdAt)
            put("updated_at", t.updatedAt)
        }
        db.insert("team_tasks", null, cv)
    }

    /** 局部更新：只写变过的字段，updated_at  always 刷新。 */
    fun update(id: String, block: (TeamTask) -> TeamTask) {
        val cur = get(id) ?: return
        val next = block(cur).copy(updatedAt = System.currentTimeMillis())
        val cv = ContentValues().apply {
            put("session_id", next.sessionId)
            put("project_dir", next.projectDir)
            put("title", next.title)
            put("instruction", next.instruction)
            put("type", next.type)
            put("status", next.status)
            put("branch", next.branch)
            put("workdir", next.workdir)
            put("model_id", next.modelId)
            put("character_id", next.characterId)
            put("retries", next.retries)
            put("result", next.result)
            put("created_at", next.createdAt)
            put("updated_at", next.updatedAt)
        }
        db.update("team_tasks", cv, "id = ?", arrayOf(id))
    }

    fun get(id: String): TeamTask? =
        db.rawQuery("SELECT * FROM team_tasks WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) fromCursor(c) else null
        }

    /** 某主对话会话发起的任务，新的在前。 */
    fun listBySession(sessionId: Long): List<TeamTask> =
        db.rawQuery(
            "SELECT * FROM team_tasks WHERE session_id = ? ORDER BY updated_at DESC",
            arrayOf(sessionId.toString()),
        ).use { c -> buildList { while (c.moveToNext()) add(fromCursor(c)) } }

    /** 某项目目录下的任务（跨会话），供分支额度检查与看板聚合。 */
    fun listByProject(projectDir: String): List<TeamTask> =
        db.rawQuery(
            "SELECT * FROM team_tasks WHERE project_dir = ? ORDER BY updated_at DESC",
            arrayOf(projectDir),
        ).use { c -> buildList { while (c.moveToNext()) add(fromCursor(c)) } }

    /**
     * 某项目当前还占着分支的任务数：未终结（PENDING/RUNNING/REVIEWED）的任务
     * 都持有一个 team/<id> 分支，合并/失败/停止后分支即释放（由执行器删分支）。
     */
    fun activeBranchCount(projectDir: String): Int =
        db.rawQuery(
            "SELECT COUNT(*) FROM team_tasks WHERE project_dir = ? AND status IN ('PENDING','RUNNING','REVIEWED')",
            arrayOf(projectDir),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun delete(id: String) {
        db.delete("team_tasks", "id = ?", arrayOf(id))
    }

    private fun fromCursor(c: android.database.Cursor): TeamTask = TeamTask(
        id = c.getString(c.getColumnIndexOrThrow("id")),
        sessionId = c.getLong(c.getColumnIndexOrThrow("session_id")),
        projectDir = c.getString(c.getColumnIndexOrThrow("project_dir")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        instruction = c.getString(c.getColumnIndexOrThrow("instruction")),
        type = c.getString(c.getColumnIndexOrThrow("type")),
        status = c.getString(c.getColumnIndexOrThrow("status")),
        branch = c.getString(c.getColumnIndexOrThrow("branch")),
        workdir = c.getString(c.getColumnIndexOrThrow("workdir")),
        modelId = c.getString(c.getColumnIndexOrThrow("model_id")),
        characterId = c.getString(c.getColumnIndexOrThrow("character_id")),
        retries = c.getInt(c.getColumnIndexOrThrow("retries")),
        result = c.getString(c.getColumnIndexOrThrow("result")),
        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
    )
}
