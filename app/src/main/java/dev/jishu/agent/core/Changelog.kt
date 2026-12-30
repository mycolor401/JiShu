package dev.jishu.agent.core

/**
 * 应用元信息与更新公告（纯数据、纯 JVM，无 Android 依赖，可单测）。
 *
 * 为什么单独拆一个文件：
 *  - 「作者 / 仓库地址」以前根本不在 App 里出现过，用户改完代码只能口头说；
 *  - 「这一版改了什么」以前只能靠翻 git log。版本号自增到 1361 次，
 *    没有任何面向用户的更新说明，装完新版根本不知道变了什么。
 *
 * 这里只放**稳定的元信息**和**公告文本**。判断「该不该弹公告」的状态（哪个版本
 * 已看过）放在 Prefs，渲染放 UI —— 数据与状态机分离，方便单测。
 */

/** 应用级元信息：作者与仓库入口。 */
object AppMeta {
    /** 作者 GitHub 用户名。 */
    const val AUTHOR = "mycolor401"
    /** 作者主页。 */
    const val AUTHOR_URL = "https://github.com/mycolor401"
    /** 项目仓库。 */
    const val REPO_URL = "https://github.com/mycolor401/JiShu"
    /** 最新版发布页（README 顶部的下载徽章指向它）。 */
    const val RELEASES_URL = "https://github.com/mycolor401/JiShu/releases/latest"
}

/** 一个版本的更新公告。 */
data class ReleaseNote(
    /** versionName，与 build.gradle 的 versionName 一致，用于和当前安装版本比对。 */
    val version: String,
    /** 发布日期（人类可读，只用于展示，不参与判定）。 */
    val date: String,
    /** 一句话概括这一版的主线。 */
    val headline: String,
    /** 分组条目。 */
    val groups: List<Group>,
) {
    data class Group(val name: String, val items: List<String>)
}

/**
 * 更新公告数据源。
 *
 * 排序约定：**新的在前**（releases[0] 是最新版本）。
 * 只写「用户能感知到的东西」——修了哪个内部重构、删了几个变量不写，
 * 用户看公告是想知道「装完新版多了什么/修了什么」。
 */
object Changelog {

    val releases: List<ReleaseNote> = listOf(
        ReleaseNote(
            version = "1.3.0",
            date = "2026-12-30",
            headline = "换上 COUI 新界面，设置改层级页，思考不再重复",
            groups = listOf(
                ReleaseNote.Group("界面", listOf(
                    "全 App 控件迁到 COUI（ColorOS 风格组件库）：按钮、开关、输入框、弹窗菜单、设置行、滑杆统一新样式",
                    "管理中心重组：23 个功能六组白卡，工具与能力并入一级，不再层层折叠",
                    "设置改二级/三级/四级页面：编辑模型、提示词、MCP、技能等都是整页表单，未保存返回会提醒",
                    "说明文字全显不省略；右侧消耗洞察面板升级（大数字、趋势、供应商与模型排行、账本明细）",
                    "全局点击涟漪与阴影收一档，消息底部统计同行对齐不再省略",
                )),
                ReleaseNote.Group("智能体", listOf(
                    "治重复思考：工具回合回传思考内容，模型不再每轮重读原话重新分析，也不再显得变笨",
                    "点停止真正掐断上游生成（不再继续计费），流式增量不丢，胶囊与通知同步收尾",
                    "流式假活看门狗：180 秒无新事件自动判中断并给「继续」入口",
                    "后台灵动岛三样式（圆点/胶囊/卡片）生命周期修复：停止收尾、旋转对齐、服务防僵尸",
                )),
                ReleaseNote.Group("构建与环境", listOf(
                    "构建链升 Gradle 9.6 / AGP 9.5 / Kotlin 2.5，机内构建与 CI 同一套",
                    "Linux 环境页档位化：Debian 13 / Ubuntu / Kali 等预置按需下载，Python/Node/Go/Rust/Flutter 工具链一键装",
                    "出包前强制跑单元测试，测试不过不出包",
                )),
                ReleaseNote.Group("其他", listOf(
                    "任务中枢瘦身：只留需要你处理、运行中、最近完成；每日简报与场景自动化并入管理中心",
                    "关于页新增开源致谢，版本号升 1.3.0",
                )),
                ReleaseNote.Group("1480 修复", listOf(
                    "二级页顶栏玻璃接上：管理中心、编辑页等六个叠层页顶栏半透明，内容从栏下滚过（主题页开关控制）",
                    "卡片高光浅色下生效：分组卡顶部主色高光线，拖滑块立刻可见",
                    "清掉已不存在的底栏玻璃死开关",
                    "主题外观页优化：五组白卡分组，色板整行均布，按钮等宽",
                    "用户消息页脚贴气泡右端对齐，不再孤悬屏幕左缘",
                )),
            ),
        ),
        ReleaseNote(
            version = "1.2.8",
            date = "2026-12-14",
            headline = "把「跑得怎么样」变成能看的数字，看清楚屏幕，留痕每次决策",
            groups = listOf(
                ReleaseNote.Group("评测与验证", listOf(
                    "评测核心：直接读 engine.log 算出工具成功率、平均轮次、token 缓存命中率、上下文压缩率、退出原因分布",
                    "五项新能力落成纯逻辑模块并配单测：上下文压缩保真检查、失败分类与恢复策略、路径与命令最小权限判定、记忆召回排序、决策依据追溯",
                    "单测 346 条全绿，纳入出包流程",
                )),
                ReleaseNote.Group("可观测性", listOf(
                    "设置 → 运行与诊断：一键导出评测报告（Markdown，含全局指标 + 当前会话 + 最近关键事件）",
                    "同一入口还能导出原始 engine.log，遇到问题直接把文件发出来，不用口述「刚才断了」",
                    "engine.log 新增 decision 事件：审批是否弹窗、上下文是否压缩、命令是否拦截，都带理由",
                )),
                ReleaseNote.Group("看屏幕", listOf(
                    "ui_dump 默认输出结构化摘要：先列可操作元素（带中心坐标），再列屏上文字",
                    "同一份原始控件树仍可取回：ui_dump 传 raw=true",
                )),
                ReleaseNote.Group("交互与视觉", listOf(
                    "修复 11 处圆角涟漪外露：思考块、工具块等可点区域的灰方角收进圆角内",
                    "Material 3 Expressive 手感：按钮按压弹性回弹、折叠块展开收起弹性过渡、主题页一体式分段控件",
                )),
            ),
        ),
    )

    /** 最新一版公告。 */
    fun latest(): ReleaseNote = releases.first()

    /**
     * 自动公告：出包时由 gradle 生成、随 APK 打进 assets/changelog.txt 的那份。
     *
     * 为什么要有它：手写 releases 列表要求每次发版都改源码，实际做不到——
     * 而且更早的判定挂的是 versionName（固定 1.2.8），看过一次之后
     * lastSeenVersion 就永远是 1.2.8，再出新包也不会弹。
     *
     * 现在改为：**按 versionCode 判定**（它每次出包自增），内容由构建期生成：
     *   docs/changelog-draft.md（有就取，出包后清空）
     *   → 没写就退回 git 提交标题
     *   → 都没有则不出公告（不弹空框）
     */
    data class AutoRelease(
        val code: Int,
        val date: String,
        val items: List<String>,
    ) {
        /** 转成统一的公告结构，复用现有渲染组件（设置页手动入口也用同一个）。 */
        fun toReleaseNote(versionName: String): ReleaseNote = ReleaseNote(
            version = if (versionName.isBlank()) "($code)" else "$versionName($code)",
            date = date,
            headline = "本次构建（$code）的改动",
            groups = listOf(ReleaseNote.Group("改动", items)),
        )
    }

    /**
     * 解析构建期生成的 changelog.txt。格式刻意做成纯文本、逐行：
     *   code=1398
     *   date=2026-12-15
     *   - 修了 xxx
     * 不用 JSON：org.json 在 JVM 单测里是桩、一调用就崩，而这里要能单测。
     */
    fun parseAuto(raw: String): AutoRelease? {
        var code = 0
        var date = ""
        val items = ArrayList<String>()
        raw.lineSequence().forEach { line ->
            val t = line.trim()
            when {
                t.startsWith("code=") -> t.removePrefix("code=").trim().toIntOrNull()?.let { code = it }
                t.startsWith("date=") -> date = t.removePrefix("date=").trim()
                t.startsWith("- ") -> t.removePrefix("- ").trim().takeIf { it.isNotEmpty() }?.let { items.add(it) }
            }
        }
        // 没有条目的公告等于没有公告：不弹空框
        if (code <= 0 || items.isEmpty()) return null
        return AutoRelease(code, date, items)
    }

    /**
     * 该不该弹自动公告：当前构建号比上次看过的大。
     *
     * 和 versionName 比的好处：versionName 长期停在 1.2.8（改它要动 build.gradle），
     * 而 versionCode 每次出包单调自增，天然就是「这一版是不是新的」的判据。
     */
    fun shouldAnnounceCode(currentCode: Int, lastSeenCode: Int): Boolean =
        currentCode > 0 && currentCode > lastSeenCode

    /**
     * 按版本号取公告。版本号兼容带前缀（v1.2.8）的写法。
     * 取不到返回 null —— 调用方据此决定「这次不弹」而不是弹一条空白公告。
     */
    fun forVersion(version: String): ReleaseNote? {
        val v = version.trim().removePrefix("v").removePrefix("V")
        if (v.isEmpty()) return null
        return releases.firstOrNull { it.version == v }
    }

    /**
     * 是否需要弹公告：已看过的版本号与当前不同，且当前版本确实有公告。
     * 这条判定是纯函数，单测直接钉住——它错了要么该看的时候没弹，要么每次启动都弹。
     */
    fun shouldAnnounce(currentVersion: String, lastSeenVersion: String): Boolean {
        val cur = currentVersion.trim().removePrefix("v").removePrefix("V")
        if (cur.isEmpty()) return false
        val seen = lastSeenVersion.trim().removePrefix("v").removePrefix("V")
        if (cur == seen) return false
        return forVersion(cur) != null
    }
}
