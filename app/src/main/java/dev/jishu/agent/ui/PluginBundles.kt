package dev.jishu.agent.ui

data class BundleSkill(val name: String, val markdown: String)

data class PluginBundle(
    val id: String,
    val name: String,
    val desc: String,
    val icon: String,
    val skills: List<BundleSkill>,
    /** 环境真装：装配时一并真装的工具/环境 id。ENV_TOOLS 里的 id(python/uv/node/apk)，
     *  以及特殊值 "build_env"=构建 rootfs(gradle/java/SDK/Maven)。空=只装技能文档。 */
    val envToolIds: List<String> = emptyList(),
)

/** 预定义插件套件（模块三）：一键装=批量 create 技能 */
val PLUGIN_BUNDLES = listOf(
    PluginBundle(
        id = "android_stack",
        name = "Android 全栈",
        desc = "Gradle 构建 / 签名 / APK 分析一条龙；装配时真装构建环境(gradle/java/SDK)。",
        icon = "🤖",
        envToolIds = listOf("build_env", "apk"),
        skills = listOf(
            BundleSkill("android-build", "# Android 构建\n\n用 gradle 构建 APK：`gradle assembleDebug` 出调试包，`gradle assembleRelease` 出正式包。必须加 `--no-daemon -Dorg.gradle.vfs.watch=false -Djava.io.tmpdir=<项目>/.gradle-tmp`。产物在 `<项目>/build/outputs/apk/<debug|release>/`。"),
            BundleSkill("android-sign", "# APK 签名\n\n用 apksigner 给 release 包签名：先 zipalign，再 `apksigner sign --ks <keystore> --ks-key-alias <alias> --out signed.apk unsigned.apk`。校验用 `apksigner verify --print-certs signed.apk`。"),
            BundleSkill("android-analyze", "# APK 分析\n\n用 aapt2 拆包看信息：`aapt2 dump badging app.apk` 看包名/权限/启动 Activity；`aapt2 dump permissions app.apk` 看权限清单；`unzip -l app.apk` 看资源。"),
        ),
    ),
    PluginBundle(
        id = "code_search",
        name = "代码检索",
        desc = "rg/find/git 全套路数，快速定位符号、引用与历史。",
        icon = "🔍",
        skills = listOf(
            BundleSkill("ripgrep", "# 全文检索\n\n优先用 `rg`（ripgrep）搜代码：`rg \"关键词\"` 递归搜索，`rg -t kotlin \"类名\"` 按类型过滤，`rg -l` 只列文件名，`rg -n` 带行号。比 grep 快且默认忽略 .git。"),
            BundleSkill("code-nav", "# 代码导航\n\n定位定义与引用：`rg \"class 类名|fun 方法名\"` 找定义；`rg \"方法名\\(\"` 找调用点；`find . -name \"*.kt\"` 按扩展名列文件；`tree -L 2` 看目录结构。"),
            BundleSkill("git-archaeology", "# Git 考古\n\n查代码历史：`git log --oneline -20` 看提交；`git log -p -S \"关键词\"` 查某字符串的引入/删除；`git blame 文件` 看每行作者；`git log --follow 文件` 跨重命名追踪。"),
        ),
    ),
    PluginBundle(
        id = "python_ai",
        name = "Python & AI",
        desc = "装配时真装 python3/uv；跑脚本、管环境，pandas/numpy 做数据分析。",
        icon = "🐍",
        envToolIds = listOf("python", "uv"),
        skills = listOf(
            BundleSkill("python-run", "# Python 运行\n\n用 `python3 脚本.py` 跑脚本，`python3 -c \"代码\"` 跑单行。装包用 `pip3 install 包名`。注意本机 python3 是 3.9，numpy 2.0.2 已预装，scipy 不可用。"),
            BundleSkill("uv-env", "# uv 环境管理\n\n用 uv 管 Python 环境和依赖：`uv venv` 建虚拟环境，`uv pip install 包` 装包，`uv run 脚本.py` 在环境里跑。比 pip 快很多，适合快速搭 AI 实验环境。"),
            BundleSkill("pandas-analysis", "# pandas 数据分析\n\n用 pandas/numpy 做数据分析：读 CSV 用 `pd.read_csv`，分组聚合用 `groupby`，画图用 matplotlib。注意 scipy 不可用，统计检验要手写或换 scikit-learn。详细分析流程见技能 `data-analysis`。"),
        ),
    ),
    PluginBundle(
        id = "node_web",
        name = "Node & Web",
        desc = "装配时真装 node/npm；跑服务、构建前端，vite/webpack 一把梭。",
        icon = "🌐",
        envToolIds = listOf("node"),
        skills = listOf(
            BundleSkill("node-run", "# Node 运行\n\n用 `node 脚本.js` 跑 JS，`node -e \"代码\"` 跑单行。装依赖用 `npm install`，跑脚本用 `npm run`。适合写构建脚本、CLI 工具。"),
            BundleSkill("npm-build", "# 前端构建\n\n标准前端流程：`npm install` 装依赖，`npm run build` 构建，`npm run dev` 起开发服务。产物在 dist/ 或 build/。"),
            BundleSkill("web-scaffold", "# Web 脚手架\n\n快速搭前端：`npm create vite@latest` 建 Vite 项目，`npx create-react-app` 建 CRA。按需选 React/Vue/Svelte。"),
        ),
    ),
)
