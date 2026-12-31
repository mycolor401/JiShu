package dev.jishu.agent.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.AppMeta
import dev.jishu.agent.core.Changelog
import dev.jishu.agent.core.ReleaseNote

/**
 * 读本次构建的自动公告（assets/changelog.txt，构建期由 gradle 生成）。
 *
 * 根级自动弹窗和设置页「查看更新公告」共用它：两处读同一份数据，
 * 不会出现「自动弹的是这版、手动点开是上一版」。
 * 没有该文件 / 解析不出条目都返回 null，调用方自行回退到手写的 releases。
 */
@Composable
fun rememberAutoNote(): ReleaseNote? {
    val ctx = LocalContext.current
    val verName = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
            .getOrNull().orEmpty()
    }
    return remember(verName) {
        runCatching {
            ctx.assets.open("changelog.txt").bufferedReader().use {
                Changelog.parseAuto(it.readText())?.toReleaseNote(verName)
            }
        }.getOrNull()
    }
}

/**
 * 更新公告弹窗。
 *
 * 为什么挂在根级（和审批/提问弹窗同级）：公告是「进 App 就该看到」的一次性信息，
 * 挂在具体页面里会随页面切走丢掉，而且设置页里已经有一份手动的「查看更新公告」入口，
 * 两处共用同一个渲染组件，避免文案写两份将来对不上。
 */
@Composable
fun UpdateAnnounceDialog(state: AppState) {
    val ctx = LocalContext.current
    // 当前构建号（versionCode，每次出包自增）。判定用它而不是 versionName ——
    // versionName 长期固定 1.2.8，看一次之后 lastSeenVersion 就永远是 1.2.8，
    // 后面每个新包都不会再弹（这正是之前公告"不会自动弹"的根因）。
    val info = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
    }
    val code = remember {
        info?.let {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) it.longVersionCode.toInt()
            else @Suppress("DEPRECATION") it.versionCode
        } ?: 0
    }
    val verName = remember { info?.versionName.orEmpty() }

    // 构建期生成的公告（assets/changelog.txt，见 build.gradle 的 generateChangelog：
    // 优先取 docs/changelog-draft.md，没写就回退最近一次 git 提交标题）。
    val auto = remember(code) {
        runCatching {
            ctx.assets.open("changelog.txt").bufferedReader().use { Changelog.parseAuto(it.readText()) }
        }.getOrNull()
    }
    // 只判定一次并记住：关掉时写 prefs 会让判定变成 false，
    // 若直接以它做可见性条件，弹窗会在用户点「知道了」的瞬间消失（看不出点没点动）。
    var visible by remember {
        mutableStateOf(
            Changelog.shouldAnnounceCode(code, state.prefs.lastSeenCode) && auto != null
        )
    }
    // 本次构建没有公告（auto == null）时也把构建号记为已看：
    // 公告是构建期产物，这个包以后也不会突然有公告，留着未看标记
    // 只会让「等公告关掉再自动查更新」的门控（App.kt）每次启动都白等。
    LaunchedEffect(code, auto) {
        if (auto == null && code > 0 && state.prefs.lastSeenCode < code) {
            state.prefs.lastSeenCode = code
        }
    }
    if (!visible) return
    /*
     * 只认构建期公告，不再回退手写 releases 列表。
     * 之前的回退是个真 bug：versionCode 每次出包自增，而手写列表停在 1.2.8——
     * 任何一个没写 changelog-draft 的新包都会把 1.2.8 的旧公告重新弹出来，
     * 用户看到的就是「更新了个寂寞，公告还是上上版的评测报告」。
     * 本次构建没有公告（auto == null）就不弹，宁缺毋滥。
     * 设置页的手动「查看更新公告」入口仍保留回退（那是用户主动要看，给旧的也比空白强）。
     */
    val note = auto?.toReleaseNote(verName) ?: return
    ChangelogDialog(
        note = note,
        onDismiss = {
            // 记下「这个构建号看过了」，下次出包 code 变了才会再弹
            state.prefs.lastSeenCode = code
            visible = false
        },
        onOpenRepo = {
            openUrl(ctx, AppMeta.RELEASES_URL)
            state.prefs.lastSeenCode = code
            visible = false
        },
    )
}

/**
 * 公告正文的分组条目渲染。
 *
 * 抽出来是为了让「安装后自动弹的公告」和「在线更新弹窗里的新版说明」
 * 长得一模一样：前者读本地 assets/changelog.txt，后者读 GitHub release 正文
 * （已由 Updater.parseNotes 归一成同样的分组结构）。两处共用同一份渲染，
 * 不再出现「两个弹窗两套排版」。
 */
@Composable
fun ChangelogGroups(
    groups: List<ReleaseNote.Group>,
    maxHeight: androidx.compose.ui.unit.Dp = 420.dp,
    footer: String? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        groups.forEach { g ->
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Surface(shape = ChipShape, color = Line) {
                    Text(
                        g.name,
                        color = TextSub,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                g.items.forEach { item ->
                    Row(Modifier.fillMaxWidth()) {
                        Text("· ", color = TextDim, fontSize = 13.sp, lineHeight = 19.sp)
                        Text(item, color = TextMain, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                }
            }
        }
        if (footer != null) {
            Text(
                footer,
                color = TextDim,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** 公告正文渲染：标题 + 主线一句话 + 分组条目。设置页手动入口复用这个组件。 */
@Composable
fun ChangelogDialog(
    note: ReleaseNote,
    onDismiss: () -> Unit,
    onOpenRepo: (() -> Unit)? = null,
) {
    JAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = CardShape,
        title = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "更新公告",
                        color = TextMain,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Normal,
                    )
                    // 版本号取自变更记录的 tag，可能很长：占剩余宽并单行省略，
                    // 与 UpdateUi 的新版弹窗保持一致，避免把标题挤成竖排。
                    Text(
                        "  v${note.version}",
                        color = TextSub,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Text(
                    note.headline,
                    color = TextSub,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        text = {
            ChangelogGroups(
                note.groups,
                footer = "完整改动记录见仓库提交历史 · 作者 ${AppMeta.AUTHOR}",
            )
        },
        confirmButton = {
            JDialogTextButton(onClick = onDismiss) {
                Text("知道了", color = AccentDeep, fontSize = 13.sp)
            }
        },
        dismissButton = if (onOpenRepo != null) {
            {
                JDialogTextButton(onClick = onOpenRepo) {
                    Text("去仓库看看", color = TextSub, fontSize = 13.sp)
                }
            }
        } else null,
    )
}

/** 打开外部链接。失败静默——没装浏览器/被拦截时不该崩，也不值得弹错误。 */
internal fun openUrl(ctx: android.content.Context, url: String): Boolean =
    runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.isSuccess
