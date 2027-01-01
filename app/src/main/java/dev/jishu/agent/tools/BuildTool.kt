package dev.jishu.agent.tools

import dev.jishu.agent.core.ProotEnv
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.buildOutputOk
import dev.jishu.agent.store.SessionRepo
import org.json.JSONObject

/**
 * 用机枢自带的 Linux 容器在手机本地编译 Android 工程。
 *
 * 与 CodeForge / Termux 无关：proot 二进制随 APK 内置，rootfs 常驻 /data/local/tmp，
 * 全程离线，构建速度取决于 SoC（8 核机型约 4 分钟出 debug 包）。
 *
 * 风险恒 HIGH（见 ToolRiskPolicy.buildApkRisk）：没有只读 action，任何 Gradle
 * 任务都会求值工程脚本，等价于容器内任意代码执行。授权粒度按项目目录收窄，
 * 不再给整工具永久放行。
 */
class BuildTool(
    private val nativeLibDir: String,
    private val repo: SessionRepo,
    private val fallbackProject: String,
) : Tool {

    override val spec = ToolSpec(
        name = "build_apk",
        description = """用自带 proot 容器（JDK21+Gradle 9.6.0+build-tools36）本地离线编译 Android 工程。""",
        schema = objectSchema(
            props = mapOf(
                "project" to prop("string", "容器内项目根目录（含 settings.gradle）"),
                "task" to prop("string", "Gradle 任务名，默认 assembleDebug"),
                "clean" to prop("boolean", "构建前是否 clean，默认 false"),
                "timeout" to prop("integer", "超时秒数，默认 1800"),
            ),
            required = listOf("project"),
        ),
        risk = Risk.HIGH,
    )

    // 只允许安全字符，杜绝把模型给的路径/任务名拼成额外命令
    private val projectRe = Regex("^/[A-Za-z0-9._/-]+$")
    private val taskRe = Regex("^[A-Za-z][A-Za-z0-9:_-]*$")

    /** 只有脚本打印 ===BUILD_OK=== 才算成功；构建未成功不再按「成功」入库。 */
    override fun successOf(output: String): Boolean = buildOutputOk(output)

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        // 模型没显式给 project 时，用当前对话的工作副本目录（分支隔离构建的关键）；
        // APK 会落在 <项目名>.<分支名>/build/outputs/apk/ 下，不同对话互不覆盖
        var project = args.optString("project").trim()
        if (project.isBlank()) {
            // git 开：用当前对话的工作副本（隔离构建）；git 关：没建工作副本，回退主项目目录
            project = repo.sessionBranchWorkdir(rt.sessionId)?.second?.takeIf { it.isNotBlank() }
                ?: fallbackProject
                ?: throw ToolError("当前对话没有绑定工作副本目录；请先在世界里新建一个项目对话再构建")
        }
        val task = args.optString("task").ifBlank { "assembleDebug" }.trim()
        val clean = args.optBoolean("clean", false)
        val timeout = args.optInt("timeout", 1800).coerceIn(60, 3600)

        if (!projectRe.matches(project)) {
            throw ToolError("project 必须是容器内的绝对路径，且只含字母数字与 . _ / -，收到：$project")
        }
        if (!taskRe.matches(task)) {
            throw ToolError("task 不是合法的 Gradle 任务名，收到：$task")
        }
        if (!ProotEnv.prootReady(nativeLibDir)) {
            throw ToolError("proot 二进制缺失（APK 内置组件未解压），请重装 0.4.2+ 版本。")
        }
        // /data/local/tmp 属 shell_data_file，App 自身 stat 不到该目录下的文件，
        // 因此这里不做本地文件探测，改由容器内 bash 自检（见 guest 命令开头）。

        val tmpRoot = "/root/work/tmp"
        val log = "/root/work/jishu-build.log"
        val guest = buildString {
            append("[ -x /bin/bash ] || { echo '===BUILD_FAIL=== 容器 rootfs 不可用：/bin/bash 缺失，请先 build_env prepare'; exit 3; }; ")
            // Gradle 需要可写的 java.io.tmpdir，缺失会直接 "Could not initialize native services"
            append("mkdir -p ").append(tmpRoot).append(" /tmp || true; ")
            append("export GRADLE_OPTS=\"-Djava.io.tmpdir=").append(tmpRoot).append("\"; ")
            append("cd ").append(ProotEnv.sq(project)).append(" || { echo '===BUILD_FAIL=== 项目目录不存在'; exit 2; }; ")
            // AGP 自动对齐 9.5.0：与机枢自身构建链一致（Gradle 9.6.0）；
            // 就地改工程副本的两种声明形式（buildscript classpath / plugins version），用户零配置。
            // AGP 9 默认 built-in Kotlin+新 DSL，旧工程的 kotlin-android 插件会直接报错，
            // 故同时给工程副本补 opt-out（已有则不重复加），与机枢自身 gradle.properties 同口径。
            append("for f in build.gradle build.gradle.kts settings.gradle settings.gradle.kts; do [ -f \"\$f\" ] && sed -i -E 's#(com\\.android\\.tools\\.build:gradle:)[0-9.]+#\\19.5.0#g' \"\$f\"; done; ")
            append("for f in build.gradle build.gradle.kts settings.gradle settings.gradle.kts; do [ -f \"\$f\" ] && sed -i -E \"s#(id 'com\\.android\\.(application|library)' version ')[0-9.]+#\\19.5.0#g\" \"\$f\"; done; ")
            append("for f in build.gradle build.gradle.kts settings.gradle settings.gradle.kts; do [ -f \"\$f\" ] && sed -i -E 's#(id(\"com\\.android\\.(application|library)\") version \")[0-9.]+#\\19.5.0#g' \"\$f\"; done; ")
            append("grep -q '^android.builtInKotlin=' gradle.properties 2>/dev/null || printf '\\nandroid.builtInKotlin=false\\nandroid.newDsl=false\\n' >> gradle.properties; ")
            append("LOG=").append(log).append("; : > \$LOG; ")
            // clean 也必须带 tmpdir，否则容器内 /tmp 缺失会让 clean 直接失败（构建目录删不掉→全 UP-TO-DATE）
            if (clean) {
                append("{ gradle clean --no-daemon -Djava.io.tmpdir=").append(tmpRoot).append("; } >> \$LOG 2>&1 ")
                append("|| { echo '===BUILD_FAIL=== gradle clean 失败，构建目录未清理'; tail -20 \$LOG; exit 4; }; ")
            }
            // 不用管道吞退出码：整组重定向到日志，再从 \$? 取真实结果
            append("{ gradle ").append(task)
            append(" --no-daemon -Dorg.gradle.vfs.watch=false")
            append(" -Djava.io.tmpdir=").append(tmpRoot)
            append("; } >> \$LOG 2>&1; ")
            append("RC=\$?; ")
            append("tail -60 \$LOG; ")
            append("echo '===APK 产物==='; ")
            append("find ").append(ProotEnv.sq(project))
            append(" -path '*/build/outputs/apk/*' -name '*.apk' -printf '%s bytes  %p\\n' 2>/dev/null | head -10; ")
            append("[ \$RC -eq 0 ] && echo '===BUILD_OK===' || echo \"===BUILD_FAIL=== gradle 退出码 \$RC，完整日志 \$LOG\"")
        }

        val host = ProotEnv.wrap(nativeLibDir, guest)
        val r = rt.shell(host, useRoot = false, timeoutSec = timeout, workdir = null)

        val out = r.stdout
        val ok = out.contains("===BUILD_OK===")
        return buildString {
            // 显式结论：避免模型把历史日志/残缺输出误判为成功
            append(if (ok) "结论：构建成功。" else "结论：构建未成功，不要假设产物已更新。").append('\n')
            append(out.trim().ifBlank { "(无输出)" })
            if (r.stderr.isNotBlank()) append("\n--- stderr ---\n").append(r.stderr.trim().take(2000))
            append("\n\n[退出码 ").append(r.code)
            if (r.timedOut) append("，已超时 ").append(timeout).append("s 被强制结束")
            append("]")
        }
    }
}
