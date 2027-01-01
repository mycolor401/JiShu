package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ChatGptAuth
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.llm.OpenAiClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 「我的模型」页的 ChatGPT 订阅卡（Sign in with ChatGPT 官方流程）。
 *
 * 形态：一个账号对应一条订阅模型档案（authType=chatgpt），点账号行即切到该档案；
 * 登录走系统浏览器 + 本机 loopback 回调，机枢不接触 ChatGPT 密码。
 * 文案口径：说明全显不省略、分组清晰（账号 / 用量 / 说明分开）。
 */
@Composable
fun ChatGptCard(app: AppState, onProfilesChanged: () -> Unit) {
    val p = app.prefs
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf(ChatGptAuth.accounts(p)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var loginJob by remember { mutableStateOf<Job?>(null) }
    var showWelcome by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf<ChatGptAuth.Account?>(null) }

    fun refresh() {
        accounts = ChatGptAuth.accounts(p)
        onProfilesChanged()
    }

    /** 登录成功后确保有一条指向该账号的订阅档案，并切为当前（保留已有档案的模型选择）。 */
    fun ensureProfile(account: ChatGptAuth.Account) {
        val existing = p.profiles.firstOrNull { it.isChatGpt && it.chatGptAccountId == account.id }
        val profile = existing ?: ModelProfile(
            name = "ChatGPT 订阅",
            baseUrl = ChatGptAuth.RESOURCE,
            apiKey = "",
            model = "",
            apiType = "responses",
            authType = "chatgpt",
            chatGptAccountId = account.id,
        )
        p.upsertProfile(profile)
        p.selectProfile(profile.id)
    }

    fun startLogin(existingId: String?, promptConsent: Boolean = false) {
        if (busy) return
        busy = true
        status = "正在打开浏览器，请在浏览器里完成 ChatGPT 登录与授权，完成后会自动回到机枢。"
        loginJob = scope.launch {
            try {
                val account = ChatGptAuth.signIn(p, existingId, promptConsent) { url ->
                    openUrl(ctx, url)
                }
                ensureProfile(account)
                // 登录后立刻拉一次模型清单填进档案，省得用户对着空模型名发呆
                val models = OpenAiClient(p).fetchChatGptModels(account.id).getOrNull()
                if (!models.isNullOrEmpty()) {
                    val prof = p.profiles.firstOrNull {
                        it.isChatGpt && it.chatGptAccountId == account.id
                    }
                    if (prof != null) {
                        p.upsertProfile(
                            prof.copy(
                                model = prof.model.takeIf { m -> models.any { it.first == m } }
                                    ?: models.first().first,
                                // models 只存用户启用的几个，不整份塞全量清单；
                                // 已有启用集合保留，首次登录只启用当前模型，
                                // 其余去厂商详情「可用模型」里开关挑选。
                                models = prof.models.ifEmpty {
                                    listOf(
                                        prof.model.takeIf { m -> models.any { it.first == m } }
                                            ?: models.first().first
                                    )
                                },
                            )
                        )
                    }
                }
                status = when {
                    !account.planEnabled ->
                        "已登录 ${account.label}，但还没有授权机枢使用 ChatGPT 套餐额度。" +
                            "点下面账号行的「启用套餐额度」重新授权，或改用自己的 API Key 档案。"
                    models.isNullOrEmpty() ->
                        "已登录 ${account.label} 并授权套餐额度，但模型清单没拉回来，" +
                            "请检查网络后在档案编辑页点「获取可用模型」。"
                    else -> "已登录 ${account.label}，正在使用你的 ChatGPT 套餐额度。"
                }
                if (account.planEnabled && !p.chatGptWelcomeShown) showWelcome = true
            } catch (e: ChatGptAuth.AuthException) {
                status = e.message ?: "登录失败，请重试"
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    status = "登录失败：${e.message ?: e.javaClass.simpleName}"
                } else {
                    status = "已取消登录。"
                }
            } finally {
                busy = false
                loginJob = null
                refresh()
            }
        }
    }

    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VendorIcon(glyph = "O", colorArgb = 0xFF0D0D0D, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "ChatGPT 订阅", color = TextMain, fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "官方登录 · 套餐额度", color = TextDim, fontSize = 12.5.sp,
                    lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        JHint(
            "登录 ChatGPT 后，机枢的请求走官方接口并使用你的套餐额度（Plus / Pro 等），" +
                "不需要另外买 API 额度，也不用填 API Key。登录在系统浏览器里完成，机枢拿不到你的密码；" +
                "授权凭据只加密保存在本机，不进备份文件。"
        )
        JHint(
            "注意：套餐用量是共享的——Plus 的五小时限额在 ChatGPT 官方应用和所有接入套餐的应用之间共用，" +
                "机枢里用掉的额度会占同一份；Pro 不受五小时限额影响。"
        )

        if (accounts.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            JDivider()
            accounts.forEach { account ->
                val profile = p.profiles.firstOrNull {
                    it.isChatGpt && it.chatGptAccountId == account.id
                }
                val isCurrent = profile != null && profile.id == p.activeProfileId
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    account.label,
                                    color = TextMain,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Normal,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(6.dp))
                                when {
                                    isCurrent && account.signedIn && account.planEnabled ->
                                        JStatusChip("使用中", JChipKind.Ok)
                                    !account.signedIn -> JStatusChip("已登出", JChipKind.Neutral)
                                    !account.planEnabled -> JStatusChip("未授权额度", JChipKind.Warn)
                                    else -> JStatusChip("已登录", JChipKind.Neutral)
                                }
                            }
                            Text(
                                when {
                                    !account.signedIn ->
                                        "已登出，账号记录保留，重新登录会复用原来的注册，不会新建一个应用。"
                                    !account.planEnabled ->
                                        "已登录，但还没有授权机枢使用套餐额度，现在还不能用这个账号发请求。"
                                    profile == null ->
                                        "已授权套餐额度。点「使用」会为这个账号建一条订阅模型档案并切换过去。"
                                    else ->
                                        "模型 ${profile.model.ifBlank { "未选择" }} · 使用 ChatGPT 套餐额度"
                                },
                                color = TextDim,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            !account.signedIn -> JButton(
                                "重新登录", kind = JBtn.Secondary, small = true, enabled = !busy,
                            ) { startLogin(account.id) }
                            !account.planEnabled -> JButton(
                                "启用套餐额度", kind = JBtn.Secondary, small = true, enabled = !busy,
                            ) { startLogin(account.id, promptConsent = true) }
                            !isCurrent -> JButton(
                                "使用这个账号", kind = JBtn.Secondary, small = true, enabled = !busy,
                            ) {
                                ensureProfile(account)
                                status = "已切换到 ${account.label}，使用 ChatGPT 套餐额度。"
                                refresh()
                            }
                        }
                        if (account.signedIn) {
                            JButton(
                                "登出", kind = JBtn.Ghost, small = true, enabled = !busy,
                            ) { confirmSignOut = account }
                        }
                    }
                }
                JDivider()
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JButton(
                if (busy) "等待浏览器授权…" else "Continue with ChatGPT",
                enabled = !busy,
            ) { startLogin(null) }
            if (busy) {
                JButton("取消", kind = JBtn.Ghost, small = true) { loginJob?.cancel() }
            }
        }
        if (accounts.isNotEmpty()) {
            JHint("上面的按钮是添加另一个 ChatGPT 账号或工作区；已有账号切换用账号行里的「使用这个账号」，不用先登出。")
        }
        if (status.isNotBlank()) {
            Text(
                status,
                color = TextSub,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }

        Spacer(Modifier.height(4.dp))
        JDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("套餐用量", color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    "在 ChatGPT 设置里查看套餐用量、机枢的应用限额，也可以随时断开授权。",
                    color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            JButton("管理用量", kind = JBtn.Secondary, small = true) {
                openUrl(ctx, "https://chatgpt.com/settings/usage")
            }
        }
    }

    if (showWelcome) {
        JAlertDialog(
            onDismissRequest = {
                showWelcome = false
                p.chatGptWelcomeShown = true
            },
            title = { Text("正在使用你的 ChatGPT 套餐") },
            text = {
                Text(
                    "机枢里符合条件的请求会使用你的 ChatGPT 套餐额度。" +
                        "用量和应用限额可以在 ChatGPT 设置 → Usage 里查看和管理，" +
                        "也可以随时在那里断开机枢的授权。"
                )
            },
            confirmButton = {
                JButton("知道了", small = true) {
                    showWelcome = false
                    p.chatGptWelcomeShown = true
                }
            },
        )
    }

    confirmSignOut?.let { account ->
        JAlertDialog(
            onDismissRequest = { confirmSignOut = null },
            title = { Text("登出 ${account.label}？") },
            text = {
                Text(
                    "会撤销机枢这台设备上的登录凭据并清除本机保存的令牌。" +
                        "账号记录会保留，下次重新登录复用原来的注册；" +
                        "订阅模型档案也会保留，但登出期间不能用它发请求。"
                )
            },
            confirmButton = {
                JButton("登出", kind = JBtn.Danger, small = true) {
                    confirmSignOut = null
                    busy = true
                    status = "正在登出…"
                    scope.launch {
                        val confirmed = runCatching { ChatGptAuth.signOut(p, account.id) }
                            .getOrDefault(false)
                        status = if (confirmed) {
                            "已登出 ${account.label}，远程凭据已撤销。"
                        } else {
                            "已在本机登出 ${account.label}，但远程撤销没有确认成功。" +
                                "如需彻底断开，请到 ChatGPT 设置 → Usage 里断开机枢的授权。"
                        }
                        busy = false
                        refresh()
                    }
                }
            },
            dismissButton = {
                JButton("取消", kind = JBtn.Ghost, small = true) { confirmSignOut = null }
            },
        )
    }
}
