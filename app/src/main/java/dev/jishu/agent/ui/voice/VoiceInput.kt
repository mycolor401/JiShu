package dev.jishu.agent.ui.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.AsrClient
import dev.jishu.agent.core.VoiceEngine
import dev.jishu.agent.core.VoiceEvent
import dev.jishu.agent.core.VoiceMachine
import dev.jishu.agent.core.VoicePhase
import dev.jishu.agent.core.VoiceState
import dev.jishu.agent.ui.AccentDeep
import dev.jishu.agent.ui.AccentSoft
import dev.jishu.agent.ui.AppState
import dev.jishu.agent.ui.CardAlt
import dev.jishu.agent.ui.Danger
import dev.jishu.agent.ui.DangerSoft
import dev.jishu.agent.ui.TextMain
import dev.jishu.agent.ui.Perms
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 语音输入控制器：权限申请、内置离线识别（Vosk）、MediaRecorder 录音、系统识别 Intent、API 转写。
 *
 * 状态流转交给 core.VoiceMachine（纯逻辑单测覆盖），这里只做平台副作用与 IO。
 * 离线识别：模型资产首次使用时解压到 filesDir/vosk/model-cn，识别全程本机完成、不上传音频。
 * API 转写：录音文件落 cacheDir/voice，转写结束（无论成败）立刻删除，不留存。
 */
class VoiceController(
    private val ctx: Context,
    private val app: AppState,
    private val scope: CoroutineScope,
    private val onResult: (String) -> Unit,
) {
    var state by mutableStateOf(VoiceState())
        private set
    var seconds by mutableStateOf(0)
        private set

    /** 离线识别过程中的实时片段（仅用于状态条提示，不直接写入输入框） */
    var partial by mutableStateOf("")
        private set

    /** 由 rememberVoiceInput 注入：申请麦克风权限 / 拉起系统识别面板 */
    var launchPermission: (() -> Unit)? = null
    var launchRecognizer: ((Intent) -> Unit)? = null

    private var recorder: MediaRecorder? = null
    private var recFile: File? = null
    private var ticker: Job? = null
    private var transcribeJob: Job? = null
    private var offlineJob: Job? = null
    @Volatile private var offlineStopRequested = false
    @Volatile private var offlineAbort = false
    private var runId = 0
    private var pendingEngine: VoiceEngine = VoiceEngine.NONE

    private fun cancelTicker() {
        ticker?.cancel()
        ticker = null
    }

    private fun cleanupRecorder(deleteFile: Boolean) {
        val r = recorder
        recorder = null
        if (r != null) {
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        if (deleteFile) {
            recFile?.let { runCatching { it.delete() } }
            recFile = null
        }
    }

    private fun fail(msg: String) {
        cancelTicker()
        cleanupRecorder(deleteFile = true)
        partial = ""
        state = VoiceState(phase = VoicePhase.ERROR, engine = state.engine, error = msg)
        app.shell.notice = msg
    }

    private fun abortOffline() {
        offlineAbort = true
        offlineStopRequested = true
        offlineJob?.cancel()
        offlineJob = null
    }

    fun reset() {
        runId += 1
        cancelTicker()
        transcribeJob?.cancel()
        transcribeJob = null
        abortOffline()
        cleanupRecorder(deleteFile = true)
        partial = ""
        state = VoiceState()
        seconds = 0
    }

    fun cancel() = reset()

    /** 离开组合时调用：只释放资源，不写状态、不弹提示 */
    fun release() {
        runId += 1
        cancelTicker()
        transcribeJob?.cancel()
        transcribeJob = null
        abortOffline()
        cleanupRecorder(deleteFile = true)
        partial = ""
    }

    /** 点麦克风：开始 / 录音中再点 = 停止并识别（API 与离线模式） */
    fun start() {
        when (state.phase) {
            VoicePhase.LISTENING -> {
                if (state.engine == VoiceEngine.API || state.engine == VoiceEngine.OFFLINE) stopRecording()
                return
            }
            VoicePhase.TRANSCRIBING -> return
            VoicePhase.PREPARING -> return
            else -> {}
        }
        val prefs = app.prefs
        val client = AsrClient(prefs)
        // 内置离线模型是中文小模型：仅中文界面语言下可用，其它语言仍走系统识别/API
        val offlineAvailable = OfflineModel.isBundled(ctx) && supportsOffline(prefs.voiceLanguage)
        val engine = VoiceMachine.chooseEngine(
            prefs.voiceAsrEngine,
            client.hasProfile(),
            hasSystemRecognizer(ctx),
            offlineAvailable,
        )
        if (engine == VoiceEngine.NONE) {
            state = VoiceMachine.next(VoiceState(), VoiceEvent.Start(engine))
            app.shell.notice = state.error
            return
        }
        if (engine == VoiceEngine.API || engine == VoiceEngine.OFFLINE) {
            if (!Perms.micOn(ctx)) {
                pendingEngine = engine
                val lp = launchPermission
                if (lp != null) lp() else {
                    pendingEngine = VoiceEngine.NONE
                    state = VoiceMachine.next(VoiceState(), VoiceEvent.PermissionDenied)
                    app.shell.notice = state.error
                }
                return
            }
            if (engine == VoiceEngine.API) beginApi() else beginOffline()
        } else {
            beginSystem()
        }
    }

    private fun supportsOffline(lang: String): Boolean {
        val l = lang.trim()
        return l.isEmpty() || l.startsWith("zh", ignoreCase = true)
    }

    fun onPermissionResult(granted: Boolean) {
        if (!granted) {
            pendingEngine = VoiceEngine.NONE
            state = VoiceMachine.next(state, VoiceEvent.PermissionDenied)
            app.shell.notice = state.error
            return
        }
        val pe = pendingEngine
        pendingEngine = VoiceEngine.NONE
        when (pe) {
            VoiceEngine.API -> beginApi()
            VoiceEngine.OFFLINE -> beginOffline()
            else -> {}
        }
    }

    private fun startTicker(myRun: Int) {
        cancelTicker()
        ticker = scope.launch {
            while (myRun == runId && state.phase == VoicePhase.LISTENING &&
                (state.engine == VoiceEngine.API || state.engine == VoiceEngine.OFFLINE)
            ) {
                delay(1000)
                if (myRun == runId) seconds += 1
            }
        }
    }

    private fun beginApi() {
        runId += 1
        val myRun = runId
        seconds = 0
        state = VoiceMachine.next(VoiceState(), VoiceEvent.Start(VoiceEngine.API))
        val f = try {
            val dir = File(ctx.cacheDir, "voice").apply { mkdirs() }
            File(dir, "rec_" + System.currentTimeMillis() + ".m4a")
        } catch (e: Exception) {
            fail("无法创建录音文件：" + (e.message ?: e.javaClass.simpleName))
            return
        }
        try {
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16000)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(64000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            recFile = f
        } catch (e: Exception) {
            cleanupRecorder(deleteFile = true)
            runCatching { f.delete() }
            fail("无法开始录音：" + (e.message ?: e.javaClass.simpleName))
            return
        }
        startTicker(myRun)
    }

    /**
     * 内置离线识别：先解压/校验模型（首次需要几秒），再加载 Vosk + 启动 AudioRecord。
     * 识别循环在 IO 线程阻塞读取音频；停止由 offlineStopRequested 通知循环退出并取最终结果。
     */
    private fun beginOffline() {
        runId += 1
        val myRun = runId
        seconds = 0
        partial = ""
        offlineStopRequested = false
        offlineAbort = false
        cancelTicker()
        state = VoiceMachine.next(VoiceState(), VoiceEvent.Prepare(VoiceEngine.OFFLINE))
        offlineJob = scope.launch {
            val dir = try {
                withContext(Dispatchers.IO) { OfflineModel.ensureModel(ctx) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (myRun == runId) fail(e.message ?: "离线语音模型准备失败")
                return@launch
            }
            if (myRun != runId) return@launch
            val session = try {
                withContext(Dispatchers.IO) { OfflineSession.open(dir) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (myRun == runId) fail(e.message ?: "离线识别初始化失败")
                return@launch
            }
            if (myRun != runId) {
                withContext(NonCancellable + Dispatchers.IO) { session.close() }
                return@launch
            }
            partial = ""
            state = VoiceMachine.next(VoiceState(), VoiceEvent.Start(VoiceEngine.OFFLINE))
            startTicker(myRun)
            var text = ""
            var errMsg: String? = null
            try {
                text = withContext(Dispatchers.IO) {
                    session.run(
                        shouldStop = { offlineStopRequested || offlineAbort || myRun != runId },
                        isCancelled = { offlineAbort || myRun != runId },
                        onPartial = { p ->
                            if (myRun == runId) {
                                scope.launch {
                                    if (myRun == runId && state.phase == VoicePhase.LISTENING) partial = p
                                }
                            }
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errMsg = e.message ?: "离线识别失败"
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { session.close() }
            }
            if (myRun != runId) return@launch
            cancelTicker()
            if (errMsg != null) {
                fail(errMsg)
            } else if (text.isBlank()) {
                fail("没听清，请再试一次")
            } else {
                partial = ""
                state = VoiceMachine.next(state, VoiceEvent.Success(text))
                onResult(text)
            }
        }
    }

    private fun beginSystem() {
        runId += 1
        state = VoiceMachine.next(VoiceState(), VoiceEvent.Start(VoiceEngine.SYSTEM))
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, app.prefs.voiceLanguage)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "请说话…")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        val ok = runCatching {
            val lr = launchRecognizer
            if (lr != null) lr(intent) else ctx.startActivity(intent)
        }.isSuccess
        if (!ok) fail(VoiceMachine.MSG_NO_ENGINE)
    }

    fun onSystemResult(text: String?) {
        if (state.phase != VoicePhase.LISTENING || state.engine != VoiceEngine.SYSTEM) return
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) {
            state = VoiceState()
            return
        }
        state = VoiceMachine.next(state, VoiceEvent.Success(t))
        onResult(t)
    }

    /** 停止录音并产出文字：API 上传转写；离线取 Vosk 最终结果 */
    fun stopRecording() {
        if (state.phase != VoicePhase.LISTENING) return
        if (state.engine == VoiceEngine.OFFLINE) {
            offlineStopRequested = true
            state = VoiceMachine.next(state, VoiceEvent.StopRecording)
            return
        }
        if (state.engine != VoiceEngine.API) return
        cancelTicker()
        val f = recFile
        recFile = null
        val r = recorder
        recorder = null
        var stopOk = r != null
        if (r != null) {
            try { r.stop() } catch (e: Exception) { stopOk = false }
            runCatching { r.release() }
        }
        if (!stopOk || f == null || !f.isFile || f.length() <= 0L) {
            if (f != null) runCatching { f.delete() }
            fail("录音太短，请说话后重试")
            return
        }
        state = VoiceMachine.next(state, VoiceEvent.StopRecording)
        val myRun = runId
        val client = AsrClient(app.prefs)
        val profile = client.pickProfile()
        if (profile == null) {
            runCatching { f.delete() }
            fail("没有可用的转写档案：请到「设置 → 语音」配置")
            return
        }
        transcribeJob = scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    client.transcribe(f, profile, app.prefs.voiceLanguage, app.prefs.voiceAsrModel)
                }
                if (myRun != runId) return@launch
                if (text.isBlank()) {
                    fail("没听清，请再试一次")
                } else {
                    state = VoiceMachine.next(state, VoiceEvent.Success(text))
                    onResult(text)
                }
            } catch (e: Exception) {
                if (myRun == runId) fail(e.message ?: "转写失败")
            } finally {
                runCatching { f.delete() }
            }
        }
    }

    private fun hasSystemRecognizer(c: Context): Boolean {
        val pm = c.packageManager
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        val list = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return list.isNotEmpty()
    }
}

@Composable
fun rememberVoiceInput(state: AppState, onResult: (String) -> Unit): VoiceController {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestOnResult by rememberUpdatedState(onResult)
    val controller = remember(state, ctx) {
        VoiceController(ctx.applicationContext, state, scope) { text -> latestOnResult(text) }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> controller.onPermissionResult(granted) }
    val recognizerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val list = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        controller.onSystemResult(list?.firstOrNull())
    }
    SideEffect {
        controller.launchPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        controller.launchRecognizer = { intent -> recognizerLauncher.launch(intent) }
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    return controller
}

private fun fmtSec(sec: Int): String {
    val m = sec / 60
    val s = sec % 60
    return m.toString() + ":" + (if (s < 10) "0" + s else s.toString())
}

/** 输入区上方的语音状态条（IDLE 时整条不渲染） */
@Composable
fun VoiceBar(c: VoiceController) {
    val s = c.state
    LaunchedEffect(s.phase, s.error) {
        when (s.phase) {
            VoicePhase.DONE -> { delay(1300); c.reset() }
            VoicePhase.ERROR -> { delay(4500); c.reset() }
            else -> {}
        }
    }
    if (s.phase == VoicePhase.IDLE) return
    val fg = if (s.phase == VoicePhase.ERROR) Danger else TextMain
    val bg = if (s.phase == VoicePhase.ERROR) DangerSoft else CardAlt
    val title: String
    val sub: String
    when (s.phase) {
        VoicePhase.PREPARING -> {
            title = "正在准备离线语音模型…"
            sub = "首次使用需要几秒，请稍候"
        }
        VoicePhase.LISTENING -> {
            when (s.engine) {
                VoiceEngine.API -> {
                    title = "正在录音 " + fmtSec(c.seconds)
                    sub = "说完点「完成」，录音会转成文字填入输入框"
                }
                VoiceEngine.OFFLINE -> {
                    title = "正在听（离线） " + fmtSec(c.seconds)
                    sub = if (c.partial.isNotBlank()) c.partial else "说完点「完成」，文字会填入输入框"
                }
                else -> {
                    title = "正在听…"
                    sub = "在系统语音面板里说话并确认"
                }
            }
        }
        VoicePhase.TRANSCRIBING -> {
            if (s.engine == VoiceEngine.OFFLINE) {
                title = "正在识别…"
                sub = "离线识别文字，马上填入输入框"
            } else {
                title = "正在转写…"
                sub = "上传录音并识别文字"
            }
        }
        VoicePhase.DONE -> {
            title = "已转写，文字已填入输入框"
            sub = ""
        }
        VoicePhase.ERROR -> {
            title = s.error.ifBlank { "语音输入失败" }
            sub = ""
        }
        else -> {
            title = ""
            sub = ""
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Mic, null, tint = fg, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) {
                Text(sub, color = fg.copy(alpha = 0.72f), fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (s.phase == VoicePhase.LISTENING && (s.engine == VoiceEngine.API || s.engine == VoiceEngine.OFFLINE)) {
            Text(
                "完成",
                color = fg,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { c.stopRecording() }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
            Spacer(Modifier.width(2.dp))
        }
        val dismiss: () -> Unit = {
            if (s.phase == VoicePhase.DONE || s.phase == VoicePhase.ERROR) c.reset() else c.cancel()
        }
        Icon(
            Icons.Outlined.Close,
            contentDescription = "取消语音输入",
            tint = fg.copy(alpha = 0.8f),
            modifier = Modifier.size(18.dp).clip(CircleShape).clickable { dismiss() }.padding(2.dp),
        )
    }
}
