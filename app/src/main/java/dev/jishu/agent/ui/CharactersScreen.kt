package dev.jishu.agent.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.state.ToggleableState
import io.github.suqi8.coui.kmp.basic.Checkbox
import io.github.suqi8.coui.kmp.basic.CheckboxDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.UUID

/** 角色卡管理页：列表 + 详情 + 创建/编辑(基础+高级) + 导入导出(JSON+PNG) + 我的人设 */
@Composable
fun CharactersScreen(app: AppState, onBack: () -> Unit) {
    var detail by remember { mutableStateOf<CharacterCard?>(null) }
    var editing by remember { mutableStateOf<CharacterCard?>(null) }
    var creating by remember { mutableStateOf(false) }
    var persona by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    // 专家预设库选择器：assets/experts 里还没进角色库的专家，多选批量添加
    var expertPicker by remember { mutableStateOf(false) }
    var expertPicked by remember { mutableStateOf(setOf<String>()) }
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current

    // 子页逐级返回：详情/编辑/创建/人设 打开时，返回键先关当前子页回列表，
    // 不直接冒泡到根级把整个角色页退回能力页（之前一按返回就跳级退出角色页）
    BackHandler(enabled = detail != null || editing != null || creating || persona) {
        when {
            editing != null -> editing = null
            creating -> creating = false
            persona -> persona = false
            else -> detail = null
        }
    }

    // 导入：同一个入口吃 PNG 角色卡和 JSON（角色库或单卡）。
    // 按内容魔数判断而不是看扩展名——用户从微信/网盘存下来的文件经常没有扩展名，
    // 或者干脆被改成 .txt，看扩展名会直接把可用的文件拒掉。
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)?.readBytes() }.getOrNull()
        if (bytes == null) { msg = "读不到文件（权限被拒或文件已移走）"; return@rememberLauncherForActivityResult }
        val isPng = bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()
        if (isPng) {
            val c = app.importCardBytes(bytes)
            msg = if (c != null) "已导入角色卡：${c.name}" else "这个 PNG 里没有可识别的角色卡数据"
        } else {
            val text = runCatching { String(bytes, Charsets.UTF_8).removePrefix("\uFEFF") }.getOrNull().orEmpty()
            // 单张卡是 {...}，角色库是 [{...},{...}]，两种都接
            val single = if (text.trimStart().startsWith("{")) app.importCardJson(text) else null
            if (single != null) {
                msg = "已导入角色：${single.name}"
            } else {
                val (added, updated) = runCatching { app.chars.importCharacters(text) }.getOrDefault(0 to 0)
                msg = when {
                    added == 0 && updated == 0 -> "文件里没有可识别的角色数据"
                    updated == 0 -> "已导入 $added 个角色"
                    added == 0 -> "已按文件内容更新 $updated 个同 id 角色"
                    else -> "已导入 $added 个角色，更新 $updated 个"
                }
            }
        }
    }

    // 显示优先级：编辑 > 新建 > 详情 > 人设。
    // 编辑优先于详情，是为了「详情→编辑→返回→回到详情」这条逐级返回链：
    // onEdit 不再清 detail（保留详情在栈里），编辑页返回只清 editing，
    // 于是一层一层退而不是从编辑直接跳回列表。
    // 页内切换走 AnimatedContent 推拉（与根级页面同一套手感）：
    // 以前是 if/return 直接换组合，进详情和返回都硬切、无动画。
    // 目标状态带上卡片本身：退出动画期间 editing/detail 已被清掉，
    // 内容 lambda 读状态变量会画出空白页，必须读 targetState 里那份。
    val charPage: Triple<Int, String, CharacterCard?> = when {
        editing != null -> Triple(2, "edit", editing)
        creating -> Triple(1, "create", null)
        detail != null -> Triple(1, "detail", detail)
        persona -> Triple(1, "persona", null)
        else -> Triple(0, "list", null)
    }
    AnimatedContent(
        targetState = charPage,
        transitionSpec = {
            val spec = tween<androidx.compose.ui.unit.IntOffset>(
                durationMillis = 300, easing = FastOutSlowInEasing,
            )
            if (targetState.first >= initialState.first) {
                (slideInHorizontally(spec) { it } togetherWith
                    slideOutHorizontally(spec) { -it / 4 })
                    .apply { targetContentZIndex = 1f }
            } else {
                (slideInHorizontally(spec) { -it / 4 } togetherWith
                    slideOutHorizontally(spec) { it })
                    .apply { targetContentZIndex = -1f }
            }
        },
        label = "charPageSwitch",
    ) { page ->
      Box(Modifier.fillMaxSize().background(Bg)) {
        when (page.second) {
            "edit" -> page.third?.let { c ->
                CharacterEditScreen(app, c, { app.chars.saveCharacter(it); editing = null; msg = "已保存：${it.name}" }, { editing = null })
            }
            "create" -> CharacterEditScreen(app, null, { app.chars.saveCharacter(it); creating = false; msg = "已创建：${it.name}" }, { creating = false })
            "detail" -> page.third?.let { c ->
                CharacterDetailScreen(app, c, onBack = { detail = null }, onEdit = { editing = c },
                    onStart = { app.openCharacterSession(c.id) },
                    onDelete = { app.chars.deleteCharacter(c.id); detail = null; msg = "已删除角色：${c.name}" })
            }
            "persona" -> PersonaScreen(app) { persona = false }
            else -> {
            if (expertPicker) {
                val have = app.chars.characters.map { it.id }.toSet()
                val avail = remember { ExpertPresets.loadAll(ctx).filter { it.id !in have } }
                JAlertDialog(
                    onDismissRequest = { expertPicker = false },
                    containerColor = Card,
                    shape = BubbleShape,
                    title = { Text("专家预设库", fontSize = 15.sp) },
                    text = {
                        if (avail.isEmpty()) {
                            Text("库里的专家都已经在角色列表中了。", color = TextSub, fontSize = 13.sp)
                        } else {
                            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                                avail.forEachIndexed { i, c ->
                                    if (i > 0) JDivider(Modifier.padding(start = 40.dp))
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .background(
                                                if (c.id in expertPicked) AccentSoft else androidx.compose.ui.graphics.Color.Transparent,
                                                ChipShape,
                                            )
                                            .clickable {
                                                expertPicked = if (c.id in expertPicked) expertPicked - c.id else expertPicked + c.id
                                            }
                                            .padding(horizontal = 8.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            state = ToggleableState(c.id in expertPicked),
                                            onClick = {
                                                expertPicked = if (c.id in expertPicked) expertPicked - c.id else expertPicked + c.id
                                            },
                                            colors = CheckboxDefaults.checkboxColors(
                                                checkedBackgroundColor = Accent,
                                                checkedForegroundColor = androidx.compose.ui.graphics.Color.White,
                                                uncheckedBackgroundColor = TextDim,
                                            ),
                                        )
                                        Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                            Text("${c.avatar} ${c.name}", color = TextMain, fontSize = 16.sp)
                                            if (c.description.isNotBlank()) {
                                                // 折行时点描述展开全文，不会连带勾选这一行
                                                ExpandableDesc(
                                                    c.description,
                                                                                                fontSize = 12.5.sp,
                                                    lineHeight = 17.sp,
                                                    modifier = Modifier.padding(top = 3.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        JDialogTextButton(onClick = {
                            val add = avail.filter { it.id in expertPicked }
                            add.forEach { app.chars.saveCharacter(it) }
                            msg = if (add.isEmpty()) "" else "已添加 ${add.size} 位专家到角色库"
                            expertPicker = false
                        }) { Text("添加", color = AccentDeep, fontSize = 13.sp) }
                    },
                    dismissButton = {
                        JDialogTextButton(onClick = { expertPicker = false }) { Text("取消", color = TextSub, fontSize = 13.sp) }
                    },
                )
            }

            val list = remember(app.chars.characters, query) {
                if (query.isBlank()) app.chars.characters
                else app.chars.characters.filter {
                    it.name.contains(query, true) ||
                        it.tags.any { t -> t.contains(query, true) } ||
                        // 技能也能搜：用户常按「我会做什么」找角色，而不是按角色名
                        it.skills.any { s -> s.contains(query, true) }
                }
            }

            Column(Modifier.fillMaxSize().background(Bg)) {
                JHeader(
                    title = "角色",
                    subtitle = "${app.chars.characters.size} 个角色",
                    titleSize = 24.sp,
                    titleWeight = FontWeight.Normal,
                    titleEllipsize = true,
                    leading = { JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
                    actions = {
                        JButton("专家库", kind = JBtn.Secondary, small = true) { expertPicked = setOf(); expertPicker = true }
                        Spacer(Modifier.width(6.dp))
                        JButton("导入", kind = JBtn.Ghost, small = true) {
                            importLauncher.launch(arrayOf("image/png", "application/json", "text/plain", "*/*"))
                        }
                        Spacer(Modifier.width(6.dp))
                        JButton("导出", kind = JBtn.Ghost, small = true) {
                        // 双通道：既落一份文件（可换机/发给别人），也复制到剪贴板（随手备份/贴到别处）
                        val json = app.chars.exportCharacters()
                        clip.setText(AnnotatedString(json))
                        val dir = File("/sdcard/JiShu-cards").apply { mkdirs() }
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.getDefault()).format(java.util.Date())
                        val f = File(dir, "roles-$stamp.json")
                        val saved = runCatching { f.writeText(json) }.isSuccess && f.length() > 0
                        msg = if (saved) "已导出 ${app.chars.characters.size} 个角色到 ${f.absolutePath}，同时复制到剪贴板"
                              else "已复制 ${app.chars.characters.size} 个角色 JSON 到剪贴板（写文件失败，请检查存储权限）"
                        }
                    },
                )
                if (msg.isNotBlank()) {
                    JCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        JMonoHint(msg, color = TextSub)
                    }
                }
                JCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    JSearchField(query, { query = it }, placeholder = "搜索名称或标签")
                    JSwitchRow(
                        "自动委派（专家）",
                        if (app.chars.autoDelegate) "已开启：主 Agent 可把专业子任务派发给「可委派」角色执行" else "关闭：所有角色仅作对话，不参与自动委派",
                        app.chars.autoDelegate,
                        onChange = { app.chars.setAutoDelegateEnabled(it) },
                    )
                }
                LazyColumn(
                    state = app.charsList,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(list, key = { it.id }) { c ->
                        JCard(onClick = { detail = c }) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                    Text(c.avatar.ifBlank { "🙂" }, fontSize = 24.sp)
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            c.name,
                                            color = TextMain,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Normal,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (c.delegatable) {
                                            Spacer(Modifier.width(6.dp))
                                            JStatusChip("专家", JChipKind.Ok)
                                        }
                                    }
                                    if (c.description.isNotBlank()) {
                                        ExpandableDesc(
                                            c.description,
                                                                                fontSize = 12.5.sp,
                                            lineHeight = 17.sp,
                                            modifier = Modifier.padding(top = 3.dp),
                                        )
                                    }
                                }
                                JChevron()
                            }
                        }
                    }
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            JButton("+ 新建角色", modifier = Modifier.weight(1f), kind = JBtn.Ghost, onClick = { creating = true })
                            JButton("我的人设", modifier = Modifier.weight(1f), kind = JBtn.Ghost, onClick = { persona = true })
                        }
                        Spacer(Modifier.height(10.dp))
                        JCard {
                            JHint(
                                "我的人设：" +
                                    if (app.chars.persona.isBlank()) "未设置" else app.chars.persona
                            )
                        }
                    }
                }
            }
            }
        }
      }
    }
}
/** 角色详情页：头像/名称/作者版本/标签/简介/开始对话/我的人设开关/开场白列表/导出PNG */
@Composable
fun CharacterDetailScreen(
    app: AppState,
    c: CharacterCard,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onStart: () -> Unit,
    onDelete: () -> Unit = {},
) {
    var confirmDel by remember(c.id) { mutableStateOf(false) }
    var usePersona by remember { mutableStateOf(app.chars.usePersona) }
    var roleEnabled by remember(c.id) { mutableStateOf(c.enabled) }
    var roleDelegatable by remember(c.id) { mutableStateOf(c.delegatable) }
    var picked by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }
    val greetings = remember(c) { (listOf(c.firstMes) + c.alternateGreetings).filter { it.isNotBlank() } }

    Column(Modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() }
            Text("角色详情", color = TextMain, fontSize = 24.sp, fontWeight = FontWeight.Normal, modifier = Modifier.weight(1f).padding(start = 10.dp))
            JButton("编辑", small = true, kind = JBtn.Secondary, onClick = onEdit)
            Spacer(Modifier.width(6.dp))
            JButton("删除", small = true, kind = JBtn.Danger) { confirmDel = true }
        }
        Spacer(Modifier.height(14.dp))
        JCard {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(contentAlignment = Alignment.Center) { Text(c.avatar, fontSize = 64.sp) }
                Spacer(Modifier.height(12.dp))
                Text(c.name, color = TextMain, fontSize = 24.sp, fontWeight = FontWeight.Normal)
                val sub = buildString {
                    if (c.creator.isNotBlank()) append("作者 ${c.creator}")
                    if (c.characterVersion.isNotBlank()) { if (isNotEmpty()) append(" · "); append("v${c.characterVersion}") }
                }
                if (sub.isNotBlank()) JHint(sub)
                if (c.tags.isNotEmpty()) Row(
                    Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    c.tags.forEach { JStatusChip(it) }
                }
            }
        }
        // 专属技能：卡上声明的技能会注入人设块，这里顺手把「本机没装」的标出来，
        // 否则用户改了 skills 字段却看不到为什么没生效。
        if (c.skills.isNotEmpty()) {
            val have = remember(c.skills) { app.installedSkillNames() }
            JFlatSection(title = "专属技能") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    c.skills.forEach { s ->
                        JStatusChip(
                            if (s in have) s else "$s（未安装）",
                            if (s in have) JChipKind.Ok else JChipKind.Warn,
                        )
                    }
                }
                JHint("角色模式下会提示模型先 skill_read 读这些手册；未安装的请到「能力」页导入。")
            }
        }
        if (c.description.isNotBlank()) {
            JFlatSection(title = "简介") { JHint(c.description) }
        }
        JButton("开始对话", modifier = Modifier.fillMaxWidth(), onClick = onStart)
        Spacer(Modifier.height(10.dp))
        JCard {
            JSwitchRow("使用我的人设", if (app.chars.persona.isBlank()) "未设置人设" else app.chars.persona, usePersona, onChange = { usePersona = it; app.chars.setPersonaEnabled(it) })
        }
        Spacer(Modifier.height(10.dp))
        JCard {
            JSwitchRow("启用此角色", "停用后不在角色列表选用，也不可被委派", roleEnabled, onChange = { roleEnabled = it; app.chars.saveCharacter(c.copy(enabled = it)) })
            JSwitchRow("允许自动委派", "开启后主 Agent 可把专业子任务派发给这个角色(专家)", roleDelegatable, onChange = { roleDelegatable = it; app.chars.saveCharacter(c.copy(delegatable = it)) })
        }
        Spacer(Modifier.height(10.dp))
        if (greetings.isNotEmpty()) {
            JFlatSection(title = "开场白") {
                greetings.forEachIndexed { i, g ->
                    JCard(bg = if (i == picked) AccentSoft else Card, onClick = { picked = i }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "开场白 ${i + 1}",
                                color = TextMain,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (i == picked) JStatusChip("已选", JChipKind.Ok)
                        }
                        JHint(g)
                    }
                }
            }
        }
        JButton("导出 PNG 角色卡", kind = JBtn.Secondary, small = true) {
            val png = app.exportCardPng(c)
            if (png == null) msg = "导出失败" else {
                val dir = File("/sdcard/JiShu-cards"); dir.mkdirs()
                val f = File(dir, "${c.name}.png")
                runCatching { f.writeBytes(png) }
                msg = if (f.exists()) "已导出到 ${f.absolutePath}" else "导出失败"
            }
        }
        if (msg.isNotBlank()) JMonoHint(msg, color = TextSub, modifier = Modifier.padding(top = 6.dp))
    }

    // 删除二次确认：角色卡删了就没了（含已导入的设定），必须显式点确认
    if (confirmDel) {
        JAlertDialog(
            onDismissRequest = { confirmDel = false },
            containerColor = Card,
            shape = CardShape,
            title = { Text("删除角色", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    JHint("确定删除「${c.name}」？角色设定会一起删掉，无法撤销。")
                    JHint("已有的对话记录保留，但不会再以这个角色的身份回复。")
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = { confirmDel = false; onDelete() }) { Text("删除", color = Danger) }
            },
            dismissButton = {
                JDialogTextButton(onClick = { confirmDel = false }) { Text("取消", color = TextSub) }
            },
        )
    }
}

/** 创建/编辑页：基础(名称/头像/角色设定/开场白/备用开场白) + 高级设置(折叠) */
@Composable
fun CharacterEditScreen(app: AppState, card: CharacterCard?, onSave: (CharacterCard) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(card?.name ?: "") }
    var avatar by remember { mutableStateOf(card?.avatar ?: "🎭") }
    var description by remember { mutableStateOf(card?.description ?: "") }
    var firstMes by remember { mutableStateOf(card?.firstMes ?: "") }
    var alts by remember { mutableStateOf(card?.alternateGreetings ?: emptyList()) }
    var personality by remember { mutableStateOf(card?.personality ?: "") }
    var scenario by remember { mutableStateOf(card?.scenario ?: "") }
    var mesExample by remember { mutableStateOf(card?.mesExample ?: "") }
    var systemPrompt by remember { mutableStateOf(card?.systemPrompt ?: "") }
    var postHist by remember { mutableStateOf(card?.postHistoryInstructions ?: "") }
    var creatorNotes by remember { mutableStateOf(card?.creatorNotes ?: "") }
    var creator by remember { mutableStateOf(card?.creator ?: "") }
    var version by remember { mutableStateOf(card?.characterVersion ?: "") }
    var tags by remember { mutableStateOf(card?.tags?.joinToString("\n") ?: "") }
    var skills by remember { mutableStateOf(card?.skills?.joinToString("\n") ?: "") }
    var book by remember { mutableStateOf(card?.book ?: "") }
    var adv by remember { mutableStateOf(false) }
    // 重名/近似重复提示：新建时按名称与描述查一遍，只提示不阻断（用户可能就想要两个同名变体）
    val dup = remember(name, description, card?.id) {
        if (name.isBlank()) null else findSimilarCard(app, name.trim(), description.trim(), card?.id)
    }

    Column(Modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JIconButton(Icons.Outlined.Close, "取消") { onClose() }
            Text(if (card == null) "创建角色" else "编辑角色", color = TextMain, fontSize = 24.sp, fontWeight = FontWeight.Normal, modifier = Modifier.weight(1f).padding(start = 10.dp))
        }
        JFlatSection(title = "基础") {
            JField("名称", name, { name = it }, placeholder = "必填")
            // 近似重复提示：只警示不阻断，避免同名角色/同一专家重复入库
            dup?.let { hit ->
                Text(
                    "⚠ 已存在相似角色「${hit.name}」${if (hit.id.startsWith("expert_")) "（专家预设）" else ""}，继续保存会多出一条重复条目",
                    color = Danger, fontSize = 12.5.sp, lineHeight = 17.sp,
                )
            }
            JField("头像 emoji", avatar, { avatar = it })
            JField("角色设定", description, { description = it }, placeholder = "外貌、性格与经历", singleLine = false, maxLines = 5)
            JField("开场白", firstMes, { firstMes = it }, placeholder = "默认开场白", singleLine = false, maxLines = 4)
            alts.forEachIndexed { i, g ->
                JField("备用开场白 ${i + 1}", g, { alts = alts.toMutableList().also { l -> l[i] = it } }, singleLine = false, maxLines = 3)
            }
            JButton("+ 添加备用开场白", kind = JBtn.Ghost, small = true) { alts = alts + "" }
        }
        JCard(onClick = { adv = !adv }) {
            JCardTitle("高级设置", trailing = { JStatusChip(if (adv) "收起" else "展开", if (adv) JChipKind.Ok else JChipKind.Neutral) })
            JHint("性格、背景、示例对话、提示词、作者信息、标签与世界书")
        }
        if (adv) {
          JCard {
            JField("性格与说话风格", personality, { personality = it }, singleLine = false, maxLines = 4)
            JField("故事背景", scenario, { scenario = it }, singleLine = false, maxLines = 4)
            JField("示例对话", mesExample, { mesExample = it }, placeholder = "<START>", singleLine = false, maxLines = 4)
            JField("系统提示词", systemPrompt, { systemPrompt = it }, singleLine = false, maxLines = 4)
            JField("对话后置指令", postHist, { postHist = it }, singleLine = false, maxLines = 3)
            JField("作者备注", creatorNotes, { creatorNotes = it }, singleLine = false, maxLines = 3)
            JField("标签（每行一个）", tags, { tags = it }, singleLine = false, maxLines = 3)
            JField("专属技能（每行一个技能名）", skills, { skills = it }, placeholder = "如 debugging-playbook", singleLine = false, maxLines = 3)
            JHint("技能名对应 skills/<名字>/SKILL.md。角色模式下会提示模型先读这些手册；本机没装的会被跳过。")
            JField("作者", creator, { creator = it })
            JField("角色版本", version, { version = it })
            JField("世界书", book, { book = it }, singleLine = false, maxLines = 5)
          }
        }
        Spacer(Modifier.height(8.dp))
        JButton(if (card == null) "保存角色" else "保存", modifier = Modifier.fillMaxWidth(), enabled = name.isNotBlank(), onClick = {
            onSave(CharacterCard(
                id = card?.id ?: UUID.randomUUID().toString(),
                name = name.trim(), avatar = avatar.ifBlank { "🎭" },
                description = description.trim(), personality = personality.trim(), scenario = scenario.trim(),
                firstMes = firstMes.trim(), mesExample = mesExample.trim(), systemPrompt = systemPrompt.trim(),
                postHistoryInstructions = postHist.trim(),
                alternateGreetings = alts.map { it.trim() }.filter { it.isNotBlank() },
                creatorNotes = creatorNotes.trim(), creator = creator.trim(), characterVersion = version.trim(),
                tags = tags.split("\n").map { it.trim() }.filter { it.isNotBlank() },
                skills = skills.split("\n").map { it.trim() }.filter { it.isNotBlank() },
                characterBook = book.trim(), worldBook = book.trim(),
                plotMemory = card?.plotMemory ?: "", createdAt = card?.createdAt ?: System.currentTimeMillis(),
                // 启用/委派开关在详情页由独立开关管，编辑页不显示但必须原样带回去 ——
                // 否则「编辑一下简介」就会把专家悄悄改成停用/不可委派。
                enabled = card?.enabled ?: true,
                delegatable = card?.delegatable ?: false,
            ))
        })
    }
}

/**
 * 近似重复检测：新建/改名的角色如果和已有角色撞名或设定高度雷同，给一句提示。
 *
 * 为什么只提示不阻断：用户可能就是要建两个同名变体（不同开场白/不同人设），
 * 强行拦截会挡掉正常用法。但角色库被重复条目塞满（同一专家加两遍、同名角色三四个）
 * 又是实际发生过的困扰，所以给一条可见的警示就够了。
 *
 * 判定口径：名称归一化后完全相同 → 命中；名称互相包含且描述前 40 字高度重合 → 命中。
 */
fun findSimilarCard(app: AppState, name: String, description: String, selfId: String?): CharacterCard? {
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val target = norm(name)
    if (target.isEmpty()) return null
    val descKey = description.trim().take(40)
    return app.chars.characters.firstOrNull { c ->
        if (c.id == selfId) return@firstOrNull false
        val other = norm(c.name)
        if (other == target) return@firstOrNull true
        val nameRelated = other.isNotEmpty() && (other.contains(target) || target.contains(other))
        // 名称相关 + 描述开头几乎一致，才算「同一个角色建了两次」；
        // 只撞名字不算（「小明」这种通用名撞了很正常）
        nameRelated && descKey.isNotBlank() && c.description.trim().take(40) == descKey
    }
}

/** 我的人设：角色对话时用作 user 的称呼与身份 */
@Composable
fun PersonaScreen(app: AppState, onBack: () -> Unit) {
    var text by remember { mutableStateOf(app.chars.persona) }
    Column(Modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() }
            Text("我的人设", color = TextMain, fontSize = 24.sp, fontWeight = FontWeight.Normal, modifier = Modifier.weight(1f).padding(start = 10.dp))
        }
        Spacer(Modifier.height(10.dp))
        JCard {
            JHint("角色对话时用作你的称呼与身份。例如：你是用户，一名大学生，性格开朗，喜欢打游戏。")
            JField("人设", text, { text = it }, placeholder = "角色对你的称呼与你在故事中的身份", singleLine = false, maxLines = 8)
        }
        Spacer(Modifier.height(12.dp))
        JButton("保存", modifier = Modifier.fillMaxWidth(), onClick = { app.chars.savePersona(text.trim()); onBack() })
    }
}
