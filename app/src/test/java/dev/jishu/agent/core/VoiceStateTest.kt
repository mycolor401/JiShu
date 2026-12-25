package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStateTest {

    @Test
    fun idle_to_listening_to_transcribing_to_done() {
        var s = VoiceState()
        s = VoiceMachine.next(s, VoiceEvent.Start(VoiceEngine.API))
        assertEquals(VoicePhase.LISTENING, s.phase)
        assertEquals(VoiceEngine.API, s.engine)

        s = VoiceMachine.next(s, VoiceEvent.StopRecording)
        assertEquals(VoicePhase.TRANSCRIBING, s.phase)

        s = VoiceMachine.next(s, VoiceEvent.Success("  你好机枢  "))
        assertEquals(VoicePhase.DONE, s.phase)
        assertEquals("你好机枢", s.text)
    }

    @Test
    fun permission_denied_enters_error() {
        var s = VoiceState()
        s = VoiceMachine.next(s, VoiceEvent.PermissionDenied)
        assertEquals(VoicePhase.ERROR, s.phase)
        assertTrue(s.error.contains("麦克风"))
        // 再点取消回到空闲
        s = VoiceMachine.next(s, VoiceEvent.Cancel)
        assertEquals(VoicePhase.IDLE, s.phase)
        assertEquals("", s.error)
    }

    @Test
    fun failure_while_transcribing_enters_error() {
        var s = VoiceMachine.next(VoiceState(), VoiceEvent.Start(VoiceEngine.SYSTEM))
        s = VoiceMachine.next(s, VoiceEvent.Failure("网络错误"))
        assertEquals(VoicePhase.ERROR, s.phase)
        assertEquals("网络错误", s.error)
    }

    @Test
    fun start_with_none_engine_gives_guidance() {
        val s = VoiceMachine.next(VoiceState(), VoiceEvent.Start(VoiceEngine.NONE))
        assertEquals(VoicePhase.ERROR, s.phase)
        assertTrue(s.error.contains("配置"))
    }

    @Test
    fun auto_engine_prefers_api_then_system_then_none() {
        assertEquals(VoiceEngine.API, VoiceMachine.chooseEngine("auto", true, true))
        assertEquals(VoiceEngine.API, VoiceMachine.chooseEngine("auto", true, false))
        assertEquals(VoiceEngine.SYSTEM, VoiceMachine.chooseEngine("auto", false, true))
        assertEquals(VoiceEngine.NONE, VoiceMachine.chooseEngine("auto", false, false))
    }

    @Test
    fun explicit_engine_prefs_respected() {
        assertEquals(VoiceEngine.SYSTEM, VoiceMachine.chooseEngine("system", true, true))
        assertEquals(VoiceEngine.NONE, VoiceMachine.chooseEngine("system", true, false))
        assertEquals(VoiceEngine.API, VoiceMachine.chooseEngine("api", true, false))
        assertEquals(VoiceEngine.NONE, VoiceMachine.chooseEngine("api", false, true))
    }

    @Test
    fun auto_prefers_offline_when_bundled() {
        assertEquals(VoiceEngine.OFFLINE, VoiceMachine.chooseEngine("auto", true, true, true))
        assertEquals(VoiceEngine.OFFLINE, VoiceMachine.chooseEngine("auto", false, false, true))
    }

    @Test
    fun explicit_offline_respected() {
        assertEquals(VoiceEngine.OFFLINE, VoiceMachine.chooseEngine("offline", false, false, true))
        assertEquals(VoiceEngine.NONE, VoiceMachine.chooseEngine("offline", true, true, false))
    }

    @Test
    fun system_falls_back_to_offline_when_system_missing() {
        assertEquals(VoiceEngine.OFFLINE, VoiceMachine.chooseEngine("system", false, false, true))
        assertEquals(VoiceEngine.SYSTEM, VoiceMachine.chooseEngine("system", true, true, true))
        assertEquals(VoiceEngine.NONE, VoiceMachine.chooseEngine("system", true, false, false))
    }

    @Test
    fun prepare_then_listen_then_stop_then_failure() {
        var s = VoiceMachine.next(VoiceState(), VoiceEvent.Prepare(VoiceEngine.OFFLINE))
        assertEquals(VoicePhase.PREPARING, s.phase)
        assertEquals(VoiceEngine.OFFLINE, s.engine)

        s = VoiceMachine.next(s, VoiceEvent.Start(VoiceEngine.OFFLINE))
        assertEquals(VoicePhase.LISTENING, s.phase)

        s = VoiceMachine.next(s, VoiceEvent.StopRecording)
        assertEquals(VoicePhase.TRANSCRIBING, s.phase)

        s = VoiceMachine.next(s, VoiceEvent.Failure("模型准备失败"))
        assertEquals(VoicePhase.ERROR, s.phase)
        assertEquals("模型准备失败", s.error)

        var p = VoiceMachine.next(VoiceState(), VoiceEvent.Prepare(VoiceEngine.OFFLINE))
        p = VoiceMachine.next(p, VoiceEvent.Cancel)
        assertEquals(VoicePhase.IDLE, p.phase)
        assertEquals(VoiceEngine.NONE, p.engine)
    }

    @Test
    fun success_ignored_when_idle_after_cancel() {
        var s = VoiceMachine.next(VoiceState(), VoiceEvent.Start(VoiceEngine.API))
        s = VoiceMachine.next(s, VoiceEvent.Cancel)
        s = VoiceMachine.next(s, VoiceEvent.Success("迟到的结果"))
        assertEquals(VoicePhase.IDLE, s.phase)
        assertEquals("", s.text)
    }
}
