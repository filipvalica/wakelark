package app.wakelark.alarms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmsScreenCommandTest {
    @Test
    fun theWordsThatOpenTheScreen() {
        val yes = listOf(
            "show my alarms", "show my timers", "open alarms and timers", "Open alarms & timers", "show alarms and timers", "show me my alarms",
            "open my alarms", "open the timers", "display my timers and alarms", "bring up alarms and timers", "show my alarms and timers screen",
            "go to alarms and timers", "show my alarms please", "open alarms, timers and the stopwatch",
            // 2026-11-13: "go to the timer screen" opened a Settings page.
            "go to the timer screen", "go to the timers screen", "open the timer screen", "go to the stopwatch", "show the stopwatch", "open stopwatch",
            "open the stopwatch screen", "show my timers and stopwatch",
        )
        for (t in yes) assertTrue(t, AlarmsScreenCommand.matches(t))
    }

    @Test
    fun nearMissesStayWithTheirOwnCommandsOrTheAssistant() {
        val no = listOf(
            "list my alarms", "what alarms do i have", "set an alarm for 6", "cancel my alarms", "delete all alarms", "show me a timer recipe",
            "open the clock app", "show me how alarms work", "what timers are running", "set a timer for 5 minutes", "show my alarm settings",
            "open timer settings", "stopwatch settings", "start the stopwatch", "how long has the stopwatch been running",
            "open alarms and timers in the clock app please and then tell me how they work",
        )
        for (t in no) assertFalse(t, AlarmsScreenCommand.matches(t))
    }

    @Test
    fun theOpeningAndLockedLinesAreResultLines() {
        assertTrue(app.wakelark.service.DirectiveResult.okOf(AlarmsScreenCommand.OPENING_LINE))
        assertFalse("a screen that could not open is a failed result", app.wakelark.service.DirectiveResult.okOf(app.wakelark.ui.ScreenCommand.LOCKED_LINE))
        for (l in listOf(AlarmsScreenCommand.OPENING_LINE, app.wakelark.ui.ScreenCommand.LOCKED_LINE)) assertFalse(l.contains('—'))
    }

    @Test
    fun theScreenIsReachedBeforeTheReadOutAndTheAppCommands() {
        // Source guard: one branch in VoiceService, before CommandClaim.of (which would take "open ..." as an app and "show" as a read-out).
        val vs = java.io.File("src/main/java/app/wakelark/service/VoiceService.kt").readText()
        val screen = vs.indexOf("AlarmsScreenCommand.matches(parseText)")
        assertTrue(screen > 0)
        assertTrue(screen < vs.indexOf("var claim = CommandClaim.of(parseText"))
        assertTrue(vs.contains("runOpenScreen(text, directive, \"open_alarms\""))
    }
}
