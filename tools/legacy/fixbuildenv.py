p = "app/src/main/java/dev/jishu/agent/ui/SettingsScreen.kt"
lines = open(p, encoding="utf-8").read().split("\n")
start = next(i for i, l in enumerate(lines) if l.startswith("private fun BuildEnvSection("))
end = next(i for i in range(start + 1, len(lines)) if lines[i] == "}")
new = r'''private fun BuildEnvSection(
    app: AppState,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val ctx = LocalContext.current
    val p = remember(ctx) { Prefs(ctx) }
    var selEnv by remember { mutableStateOf(p.selectedEnvId) }
    var ready by remember { mutableStateOf<Boolean?>(null) }
    var missing by remember { mutableStateOf<List<String>>(emptyList()) }
    var running by remember { mutableStateOf(EnvInstallState.running) }
    var pct by remember { mutableStateOf(EnvInstallState.percent) }
    var detail by remember { mutableStateOf(EnvInstallState.detail) }
    var result by remember { mutableStateOf(EnvInstallState.lastResult) }
    var resultOk by remember { mutableStateOf(EnvInstallState.ok) }
    val envUrls = remember { mutableStateOf(LINUX_ENVS.associate { it.id to p.envUrl(it.id) }) }
    val curUrl = envUrls.value[selEnv] ?: ""

    suspend fun probe() {
        val su = withContext(Dispatchers.IO) { RootfsInstaller.suPath() }
        if (su == null) { ready = false; missing = listOf("su(root)"); return }
        val r = withContext(Dispatchers.IO) { RootfsInstaller.verify(su, ProotEnv.ENV_VERSION) }
        ready = r.first; missing = r.second
    }

    LaunchedEffect(Unit) { probe() }
    LaunchedEffect(Unit) {
        var lastFinished = EnvInstallState.finishedAt
        while (true) {
            running = EnvInstallState.running
            pct = EnvInstallState.percent
            detail = EnvInstallState.detail
            result = EnvInstallState.lastResult
            resultOk = EnvInstallState.ok
            if (EnvInstallState.finishedAt != lastFinished) { lastFinished = EnvInstallState.finishedAt; probe() }
            delay(400)
        }
    }

    val summary = when {
        running -> "下载/安装中 $pct% · $detail"
        ready == true -> "已就绪 · JDK17 + Gradle 8.5 + SDK 34"
        missing.contains("su(root)") -> "需要 root 权限"
        ready == false -> "未安装 · 选一个 Linux 环境下载"
        else -> "检测中…"
    }

    SettingSection(
        icon = Icons.Outlined.Build,
        title = "机枢环境",
        summary = summary,
        warn = ready == false && !running,
        expanded = expanded,
        onToggle = onToggle,
    ) {
        JCard {
            JCardTitle("Linux 环境 · 在线下载")
            Text(
                "选一个 Linux 环境在线下载，装完统一解压到机枢目录 /data/jishu/rootfs，" +
                    "之后就能在手机上编译 / 跑命令。默认推荐功能最全的完整构建环境。",
                color = TextDim, fontSize = 11.5.sp, lineHeight = 16.sp,
            )
            Spacer(Modifier.height(10.dp))
            if (running) {
                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Line)) {
                    Box(Modifier.fillMaxWidth((pct / 100f).coerceIn(0.02f, 1f)).fillMaxHeight().background(Accent))
                }
                Text("$pct%　$detail", color = TextSub, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                JHint("下载 + 解压需数分钟。期间可退出设置页，安装不中断。")
            } else {
                LINUX_ENVS.forEach { env ->
                    val on = env.id == selEnv
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected = on, onClick = { selEnv = env.id; p.selectedEnvId = env.id })
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(env.name, color = TextMain, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                if (env.recommended) { Spacer(Modifier.width(6.dp)); JChip("推荐", AccentDeep, AccentSoft) }
                            }
                            JHint(env.desc)
                            Text("约 ${env.sizeMb}MB", color = TextSub, fontSize = 10.5.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                JField(
                    "下载地址", curUrl,
                    { v -> envUrls.value = envUrls.value + (selEnv to v); p.setEnvUrl(selEnv, v) },
                    placeholder = "https://.../rootfs.bin", singleLine = true,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { EnvInstallState.reset(); EnvInstallState.start(ctx, downloadUrl = curUrl.ifBlank { p.envUrl(selEnv) }) },
                        enabled = curUrl.ifBlank { p.envUrl(selEnv) }.isNotBlank() && ready != true,
                    ) {
                        Text("在线下载安装", color = if (curUrl.ifBlank { p.envUrl(selEnv) }.isNotBlank() && ready != true) AccentDeep else TextDim, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        ready == true -> Text("✅ 可直接构建", color = AccentDeep, fontSize = 11.5.sp)
                        curUrl.ifBlank { p.envUrl(selEnv) }.isBlank() -> Text("请先配置下载地址", color = Warn, fontSize = 11.5.sp)
                        missing.isNotEmpty() && !missing.contains("su(root)") -> Text("缺：${missing.joinToString(", ").take(60)}", color = Warn, fontSize = 11.sp)
                    }
                }
                if (result != null) JHint((if (resultOk) "上次安装成功：" else "上次安装失败：") + result!!.take(300))
            }
        }
        JCard {
            JCardTitle("插件套件")
            JHint("一键装配好一组技能；标了「环境真装」的套件会连带安装上面选中的 Linux 环境/工具。")
            PLUGIN_BUNDLES.forEach { b ->
                val done = b.skills.count { it.name in app.installedSkillNames() }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(b.icon, fontSize = 22.sp)
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(b.name, color = TextMain, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        JHint(b.desc)
                        Text("技能 $done/${b.skills.size}" + if (b.envToolIds.isNotEmpty()) " · 含环境真装" else "", color = if (done == b.skills.size) Accent else TextSub, fontSize = 10.5.sp)
                    }
                    JButton(
                        when { app.pluginBusy == b.id -> "装…"; done == b.skills.size -> "重装"; else -> "一键装" },
                        small = true, kind = JBtn.Primary, enabled = app.pluginBusy == null,
                        onClick = { app.installBundle(b) },
                    )
                }
            }
            if (app.pluginMsg.isNotBlank()) JHint(app.pluginMsg)
        }
        EnvSection(app)
    }
}'''.split("\n")
lines[start:end + 1] = new
open(p, "w", encoding="utf-8").write("\n".join(lines))
print(f"OK: BuildEnvSection {start + 1}-{end + 1} -> {len(new)} 行")
