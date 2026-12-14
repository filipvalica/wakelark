package app.wakelark.testmode

import app.wakelark.ui.VoiceSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestModeTest {
    @Test fun commandTable() {
        val table = listOf(
            Triple("on", "run-1", TestModeCommand.On("run-1")),
            Triple(" ON ", " r.2_x ", TestModeCommand.On("r.2_x")),
            Triple("off", null, TestModeCommand.Off),
            Triple("new", null, TestModeCommand.NewConversation),
            Triple("voice-on", null, TestModeCommand.VoiceMode(true)),
            Triple("voice-off", null, TestModeCommand.VoiceMode(false)),
            Triple("state", null, TestModeCommand.State),
        )
        for ((cmd, run, want) in table) assertEquals(cmd, want, TestModeCommand.parse(cmd, run))
    }

    @Test fun profileAndSetCarryTheirArgument() {
        assertEquals(TestModeCommand.Profile("cad"), TestModeCommand.parse("profile", null, " cad "))
        assertEquals(TestModeCommand.Profile(null), TestModeCommand.parse("profile", null, ""))
        assertEquals(TestModeCommand.SetSetting("silence_timeout", "3500"), TestModeCommand.parse("set", null, "silence_timeout = 3500"))
        assertEquals(TestModeCommand.SetSetting("k", "a=b"), TestModeCommand.parse("set", null, "k=a=b"))
        for (bad in listOf(null, "", "novalue", "=3")) assertTrue("$bad", TestModeCommand.parse("set", null, bad) is TestModeCommand.Invalid)
        assertTrue(TestModeCommand.Profile("x").needsTestMode && TestModeCommand.SetSetting("k", "v").needsTestMode)
        assertEquals(TestModeCommand.Part("rig-test/rig-cube.png", "rig-test/rig-cube.stl"), TestModeCommand.parse("part", null, " rig-test/rig-cube.png | rig-test/rig-cube.stl "))
        assertEquals(TestModeCommand.Part("a.png", null), TestModeCommand.parse("part", null, "a.png"))
        for (bad in listOf(null, "", " | a.stl")) assertTrue("$bad", TestModeCommand.parse("part", null, bad) is TestModeCommand.Invalid)
        assertTrue(TestModeCommand.Part("a.png", null).needsTestMode)
    }

    @Test fun aSetValueTakesTheStoredTypeOrIsRefused() {
        assertEquals(true, typedSetting(false, "TRUE"))
        assertEquals(3500, typedSetting(2500, "3500"))
        assertEquals(1.25f, typedSetting(1.0f, "1.25"))
        assertEquals(9L, typedSetting(1L, "9"))
        assertEquals("relaxed", typedSetting("normal", "relaxed"))
        assertNull(typedSetting(false, "yes"))
        assertNull(typedSetting(2500, "fast"))
        assertNull(typedSetting(null, "1"))  // nothing stored yet: no new keys from the rig
    }

    @Test fun badInputIsInvalidNeverAnAction() {
        for ((cmd, run) in listOf(null to null, "" to null, "reboot" to null, "on" to null, "on" to "", "on" to "a b", "on" to "x;rm", "on" to "-lead", "on" to "é", "on" to "a".repeat(41)))
            assertTrue("$cmd/$run", TestModeCommand.parse(cmd, run) is TestModeCommand.Invalid)
    }

    @Test fun onlyTheControlsNeedTestMode() {
        assertTrue(TestModeCommand.NewConversation.needsTestMode)
        assertTrue(TestModeCommand.VoiceMode(false).needsTestMode)
        assertFalse(TestModeCommand.State.needsTestMode); assertFalse(TestModeCommand.Off.needsTestMode)
        assertFalse(TestModeCommand.On("a").needsTestMode)
    }

    @Test fun headerValue() {
        assertEquals("x-test-run", TestModeHeader.HEADER)
        assertEquals("v57-a1", TestModeHeader.clean(" v57-a1 "))
        assertEquals("a".repeat(40), TestModeHeader.clean("a".repeat(40)))
        assertNull(TestModeHeader.clean("a\r\nb")); assertNull(TestModeHeader.clean(null))
    }

    @Test fun autoOffAfterThirtyMinutes() {
        val s = TestModeState()
        assertNull(s.run(0)); assertEquals(0L, s.remainingMs(0))
        s.turnOn("r1", 1_000)
        assertEquals("r1", s.run(1_000 + 29 * 60_000 + 59_000))
        assertEquals(1_000L, s.remainingMs(1_000 + 29 * 60_000 + 59_000))
        assertFalse(s.expireIfDue(1_000 + 29 * 60_000))
        assertTrue(s.expireIfDue(1_000 + 30 * 60_000))
        assertNull(s.run(1_000 + 30 * 60_000)); assertEquals(0L, s.remainingMs(1_000 + 31 * 60_000))
        assertFalse(s.expireIfDue(1_000 + 40 * 60_000))
    }

    @Test fun turningOnAgainRestartsTheClockAndReplacesTheId() {
        val s = TestModeState()
        s.turnOn("a", 0); s.turnOn("b", 20 * 60_000)
        assertEquals("b", s.run(45 * 60_000)); assertNull(s.run(50 * 60_000))
    }

    @Test fun offIsReportedOnce() {
        val s = TestModeState(); s.turnOn("a", 0)
        assertTrue(s.turnOff()); assertFalse(s.turnOff()); assertNull(s.run(1))
    }

    @Test fun aFreshStateIsOffBecauseNothingIsStored() {
        TestModeState().turnOn("a", 0)
        assertNull(TestModeState().run(1))
    }

    @Test fun lastResultKeepsOnlyDirectiveResultLines() {
        val s = TestModeState()
        s.noteLog("Directive", "result kind=time ok=true said=\"It is 3.\"")
        s.noteLog("Directive", "begin kind=x"); s.noteLog("VoiceService", "result kind=other ok=true said=\"\"")
        assertEquals("result kind=time ok=true said=\"It is 3.\"", s.lastResult)
    }

    @Test fun readoutIsOneAsciiJsonLineInFixedOrder() {
        val r = TestModeReadout("v57", "abc-123", "idle", "result kind=time ok=true said=\"3 pm é\"", true, "run-1", false, 1799)
        assertEquals(
            "{\"build\":\"v57\",\"conversation\":\"abc-123\",\"session\":\"idle\"," +
                "\"last_result\":\"result kind=time ok=true said=\\\"3 pm \\u00e9\\\"\",\"test_mode\":\"on\",\"run_id\":\"run-1\"," +
                "\"voice_mode\":\"off\",\"remaining_s\":1799,\"private_speaker\":\"off\",\"reply_clips\":\"off\",\"plain_reply_mic\":\"off\"}",
            r.toJson(),
        )
        assertFalse(r.toJson().contains('\n'))
    }

    @Test fun readoutWhenOffAndWithAnError() {
        val j = TestModeReadout("v57", null, "listening", "", false, null, true, 0, error = "test mode is off").toJson()
        assertTrue(j.contains("\"conversation\":\"none\"") && j.contains("\"test_mode\":\"off\"") && j.contains("\"run_id\":\"\""))
        assertTrue(j.endsWith(",\"error\":\"test mode is off\"}"))
    }

    @Test fun sessionNames() {
        assertEquals("idle", TestModeReadout.sessionName(VoiceSessionState.State.Idle))
        assertEquals("listening", TestModeReadout.sessionName(VoiceSessionState.State.Listening))
        assertEquals("processing", TestModeReadout.sessionName(VoiceSessionState.State.Processing))
        assertEquals("speaking", TestModeReadout.sessionName(VoiceSessionState.State.Speaking))
        assertEquals("error", TestModeReadout.sessionName(VoiceSessionState.State.Error("x")))
    }

    @Test fun alarmStopAndDirective() {
        assertEquals(TestModeCommand.AlarmStop, TestModeCommand.parse("alarm-stop", null))
        assertTrue(!TestModeCommand.AlarmStop.needsTestMode)  // the rig's cleanup runs it after test mode is off too
        assertEquals(TestModeCommand.Directive("set an alarm for 7 am"), TestModeCommand.parse("directive", null, " set an alarm for 7 am "))
        assertTrue(TestModeCommand.Directive("x").needsTestMode)
        assertTrue(TestModeCommand.parse("directive", null, " ") is TestModeCommand.Invalid)
    }

    @Test fun privateOnNeedsTestModeAndOnlyItsOwnWord() {
        // The owner's condition (2026-11-22 14:15): only a test run, said aloud first, may count the speaker as private.
        assertEquals(TestModeCommand.PrivateOn, TestModeCommand.parse("private-on", null))
        assertTrue(TestModeCommand.PrivateOn.needsTestMode)
        assertTrue(TestModeCommand.parse("private", null) is TestModeCommand.Invalid)
    }

    @Test fun wakeOverReplyExperimentsNeedTestModeAndExactWords() {
        // The owner's yes (2026-12-09): rig-only, so only adb with test mode on can turn either one on.
        assertEquals(TestModeCommand.ReplyClipsOn, TestModeCommand.parse(" Reply-Clips-On ", null))
        assertEquals(TestModeCommand.PlainReplyMicOn, TestModeCommand.parse("plain-reply-mic-on", null))
        assertTrue(TestModeCommand.ReplyClipsOn.needsTestMode)
        assertTrue(TestModeCommand.PlainReplyMicOn.needsTestMode)
        assertTrue(TestModeCommand.parse("plain-mic", null) is TestModeCommand.Invalid)
    }

    @Test fun tasksModeAndEmptySetValue() {
        assertEquals(TestModeCommand.TasksMode("off"), TestModeCommand.parse("tasks", null, " OFF "))
        assertEquals(TestModeCommand.TasksMode("old"), TestModeCommand.parse("tasks", null, "old"))
        assertTrue(TestModeCommand.parse("tasks", null, "maybe") is TestModeCommand.Invalid)
        assertTrue(TestModeCommand.TasksMode("on").needsTestMode)
        // "calendar_exclude_notes=" sets the text to empty: parsed as a key with an empty value, and a String takes it.
        assertEquals(TestModeCommand.SetSetting("calendar_exclude_notes", ""), TestModeCommand.parse("set", null, "calendar_exclude_notes="))
        assertEquals("", typedSetting("task", ""))
    }
}
