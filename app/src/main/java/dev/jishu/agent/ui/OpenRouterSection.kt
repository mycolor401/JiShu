package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import dev.jishu.agent.core.Endpoints
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.OpenRouterAuth
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 「我的模型」页的 OpenRouter 登录卡（官方 OAuth PKCE）。
 *
 * 与 ChatGPT 订阅卡的区别要在文案里说清：这里换回的是用户自己的普通 API Key，
 * 用的是 OpenRouter 账户余额，不是订阅额度；Key 在 OpenRouter 控制台可见可删。
 * 登录成功直接建/更新一条 OpenRouter 档案并切为当前，模型清单顺手拉回来填好。
 */
@Composable
fun OpenRouterCard(app: AppState, preset: Endpoints.VendorPreset?, onProfilesChanged: () -> Unit) {
    val p = app.prefs
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var loginJob by remember { mutableStateOf<Job?>(null) }

    fun startLogin() {
        if (busy) return
        busy = true
        status = "正在打开浏览器，请在浏览器里登录 OpenRouter 并授权，完成后会自动回到机枢。"
        loginJob = scope.launch {
            try {
                val key = OpenRouterAuth.signIn { url -> openUrl(ctx, url) }
                // 已有 OpenRouter 档案就只换 Key（保留用户选的模型/参数），没有才新建。
                // 匹配容忍尾斜杠与 /api 写法；协议/鉴权一并校正，免得档案被改过
                // 协议时登录报成功、发对话却走错端点。
                fun norm(u: String) = u.trim().trimEnd('/')
                val existing = p.profiles.firstOrNull {
                    norm(it.baseUrl) == OpenRouterAuth.BASE_URL ||
                        norm(it.baseUrl) == "https://openrouter.ai/api"
                }
                val profile = existing?.copy(
                    baseUrl = OpenRouterAuth.BASE_URL,
                    apiKey = key,
                    apiType = "openai",
                    authType = "apikey",
                    chatGptAccountId = "",
                ) ?: ModelProfile(
                    name = "OpenRouter",
                    baseUrl = OpenRouterAuth.BASE_URL,
                    apiKey = key,
                    model = "",
                    apiType = "openai",
                )
                p.upsertProfile(profile)
                p.selectProfile(profile.id)
                // 顺手拉模型清单存进档案（对话页可切换）；模型名带厂商前缀靠手打必错。
                // 已选的模型一律保留（带 :nitro 等后缀的有效 ID 不在清单里也不能换掉）；
                // 没选过也不替用户乱挑——清单是字母序，第一个可能是又贵又不合适的，
                // 留空并在状态里指引去编辑页点选。
                val models = app.fetchModels(OpenRouterAuth.BASE_URL, key).getOrNull()
                // 拉清单期间被取消/档案被删：别用旧快照覆盖或复活档案
                kotlinx.coroutines.currentCoroutineContext()
                    .let { if (!it.isActive) throw kotlinx.coroutines.CancellationException() }
                val current = p.profiles.firstOrNull { it.id == profile.id }
                // 全量清单不整份写进 models（上百个会刷爆对话切换列表）：
                // models 只存用户启用的几个，登录不覆盖已有启用集合，
                // 用户去厂商详情「可用模型」里拉清单开关挑选。
                if (!models.isNullOrEmpty() && current != null &&
                    current.models.isEmpty() && current.model.isNotBlank()
                ) {
                    p.upsertProfile(current.copy(models = listOf(current.model)))
                }
                status = when {
                    models.isNullOrEmpty() ->
                        "已登录 OpenRouter 并切换到该档案，但模型清单没拉回来，" +
                            "请检查网络后在档案编辑页点「获取可用模型」。"
                    profile.model.isBlank() ->
                        "已登录 OpenRouter 并切换到该档案，厂商共有 ${models.size} 个模型。" +
                            "请在厂商详情「可用模型」里拉清单，开关挑几个启用再开始对话。费用走你的 OpenRouter 账户余额。"
                    else ->
                        "已登录 OpenRouter 并切换到该档案。想增减可用模型，去厂商详情「可用模型」里开关挑选。" +
                            "费用走你的 OpenRouter 账户余额。"
                }
            } catch (e: OpenRouterAuth.AuthException) {
                status = e.message ?: "登录失败，请重试"
            } catch (e: Exception) {
                status = if (e is kotlinx.coroutines.CancellationException) {
                    "已取消登录。"
                } else {
                    "登录失败：${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                busy = false
                loginJob = null
                onProfilesChanged()
            }
        }
    }

    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VendorIcon(glyph = "OR", colorArgb = 0xFF3F3F46, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "OpenRouter", color = TextMain, fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    preset?.tags?.joinToString(" · ") ?: "聚合 · API Key · 可登录授权",
                    color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (preset != null && preset.signupUrl.isNotBlank()) {
                JButton(preset.signupLabel, kind = JBtn.Secondary, small = true) {
                    openExternalUrl(ctx, preset.signupUrl)
                }
            }
        }
        JHint(
            "点下面按钮用官方授权登录，机枢会为你新建一把专属 API Key 并自动建好模型档案，" +
                "不用去控制台抄 Key；也可以在下面「+ 添加」手填已有 Key。" +
                "登录在系统浏览器里完成，机枢拿不到你的密码；" +
                "这把 Key 在 OpenRouter 控制台可见（名为「机枢」），不用了随时能删。"
        )
        JHint(
            "注意：这用的是你的 OpenRouter 账户余额按量计费，不是订阅套餐额度；" +
                "一把 Key 能调用 OpenRouter 上各家的模型，模型单价以 OpenRouter 为准。"
        )
        Spacer(Modifier.height(4.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JButton(
                if (busy) "等待浏览器授权…" else "登录 OpenRouter",
                enabled = !busy,
            ) { startLogin() }
            if (busy) {
                JButton("取消", kind = JBtn.Ghost, small = true) { loginJob?.cancel() }
            }
        }
        if (status.isNotBlank()) {
            JHint(status)
        }
    }
}
