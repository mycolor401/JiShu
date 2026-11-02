p = 'app/src/main/java/dev/jishu/agent/ui/SettingsScreen.kt'
s = open(p, encoding='utf-8').read()

# 1) 加 hasAsset 状态
o1 = "    var resultOk by remember { mutableStateOf(EnvInstallState.ok) }\n    val envUrls"
n1 = "    var resultOk by remember { mutableStateOf(EnvInstallState.ok) }\n    var hasAsset by remember { mutableStateOf(true) }\n    val envUrls"
assert o1 in s, "状态声明锚点未找到"
s = s.replace(o1, n1)

# 2) probe() 里探测本地包
o2 = "    suspend fun probe() {\n        val su = withContext(Dispatchers.IO) { RootfsInstaller.suPath() }"
n2 = "    suspend fun probe() {\n        hasAsset = withContext(Dispatchers.IO) { RootfsInstaller.assetAvailable(ctx) }\n        val su = withContext(Dispatchers.IO) { RootfsInstaller.suPath() }"
assert o2 in s, "probe 锚点未找到"
s = s.replace(o2, n2)

# 3) 下载按钮 + 状态块：支持「本地安装」(有本地包时 URL 可空)
old_btn = '''                Row(verticalAlignment = Alignment.CenterVertically) {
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
                }'''
new_btn = '''                val urlOk = curUrl.ifBlank { p.envUrl(selEnv) }.isNotBlank()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { EnvInstallState.reset(); EnvInstallState.start(ctx, downloadUrl = curUrl.ifBlank { p.envUrl(selEnv) }.ifBlank { null }) },
                        enabled = ready != true && (urlOk || hasAsset),
                    ) {
                        Text(if (urlOk) "在线下载安装" else "本地安装", color = if (ready != true && (urlOk || hasAsset)) AccentDeep else TextDim, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        ready == true -> Text("✅ 可直接构建", color = AccentDeep, fontSize = 11.5.sp)
                        urlOk -> Text("将在线下载后解压", color = TextSub, fontSize = 11.5.sp)
                        hasAsset -> Text("✅ 本地包可安装", color = AccentDeep, fontSize = 11.5.sp)
                        missing.isNotEmpty() && !missing.contains("su(root)") -> Text("缺：${missing.joinToString(", ").take(60)}", color = Warn, fontSize = 11.sp)
                        else -> Text("请先配置下载地址", color = Warn, fontSize = 11.5.sp)
                    }
                }'''
assert old_btn in s, "下载按钮块未找到"
s = s.replace(old_btn, new_btn)

open(p, 'w', encoding='utf-8').write(s)
print("OK: 加 hasAsset + 本地安装按钮(有本地 rootfs.bin 时 URL 可空直接装)")
