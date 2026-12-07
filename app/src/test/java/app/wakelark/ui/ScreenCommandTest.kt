package app.wakelark.ui

import app.wakelark.camera.CameraModeCommand
import app.wakelark.ui.ScreenCommand.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCommandTest {
    @Test
    fun takeMeToEachScreen() {
        val yes = mapOf(
            "take me to the chat" to Screen.CHAT, "Take me to the chat." to Screen.CHAT, "go back to the chat" to Screen.CHAT,
            "take me to the chat screen" to Screen.CHAT, "back to the conversation" to Screen.CHAT, "show me the main screen" to Screen.CHAT,
            "show my alerts" to Screen.ALERTS, "take me to alerts" to Screen.ALERTS, "open the alerts screen please" to Screen.ALERTS,
            "go to settings" to Screen.SETTINGS, "take me to preferences" to Screen.SETTINGS, "open settings" to Screen.SETTINGS,
        )
        for ((t, s) in yes) assertEquals(t, s, ScreenCommand.parse(t))
        assertEquals(Screen.SKILLS, ScreenCommand.parse("take me to skills"))
        assertEquals(Screen.SKILLS, ScreenCommand.parse("Open my skills screen."))
        assertEquals(Screen.CHAT, ScreenCommand.parse("Can you take me to the chat screen?"))
        assertEquals(Screen.ALERTS, ScreenCommand.parse("could you please show my alerts"))
    }

    @Test
    fun openTheAppBringsUpTheMainScreen() {
        for (t in listOf("open Wakelark", "open the app", "open wakelark app", "launch the app", "open Isaac", "can you open the wakelark app please")) {
            assertEquals(t, Screen.CHAT, ScreenCommand.parse(t))
        }
        val before = app.wakelark.settings.AssistantName.current
        app.wakelark.settings.AssistantName.current = "Juno"
        try { assertEquals(Screen.CHAT, ScreenCommand.parse("open Juno")) } finally { app.wakelark.settings.AssistantName.current = before }
        for (t in listOf("open wakelark settings", "open the app store", "open the appliance")) assertNull(t, ScreenCommand.parse(t))
    }

    @Test
    fun permissionsPage() {
        for (t in listOf("open permissions", "take me to the app permissions page", "can you show me the permissions")) assertTrue(t, ScreenCommand.isPermissions(t))
        for (t in listOf("open settings", "do I have permission to park here", "take me to the chat")) assertFalse(t, ScreenCommand.isPermissions(t))
    }

    @Test
    fun notAScreen() {
        // The drive bug (2026-11-17 17:53): a setting with "chat" in its name is SettingsOpenCommand's, not the chat screen.
        for (t in listOf("take me to the chat settings", "the chat was slow", "what are my alerts", "open settings for keep listening",
                "take me to the hardware store", "show me the chat history from yesterday", "go to the home screen")) {
            assertNull(t, ScreenCommand.parse(t))
        }
    }

    @Test
    fun takeMeToTheCameraIsCameraMode() {
        for (t in listOf("take me to the camera", "go to camera", "switch to the camera")) {
            assertEquals(t, CameraModeCommand.ENTER, CameraModeCommand.parse(t, active = false))
        }
    }

    @Test
    fun theScreensAreReachedBeforeSettingsCanClaimThem() {
        val vs = java.io.File("src/main/java/app/wakelark/service/VoiceService.kt").readText()
        val screen = vs.indexOf("ScreenCommand.parse(parseText)")
        assertTrue(screen > 0 && screen < vs.indexOf("SettingsOpenCommand.parse(parseText)"))
    }

    @Test
    fun fromTheBackgroundTheScreenIsOfferedByNotification() {
        assertEquals("Opening the chat. Tap the notification to open it.", ScreenCommand.backgroundLine(Screen.CHAT.line, notified = true))
        assertEquals(ScreenCommand.LOCKED_LINE, ScreenCommand.backgroundLine(Screen.CHAT.line, notified = false))
        // The service takes that route (the existing open-app mechanism) instead of the locked line when it cannot start the screen.
        val vs = java.io.File("src/main/java/app/wakelark/service/VoiceService.kt").readText()
        val run = vs.substring(vs.indexOf("private fun runOpenScreen"))
        assertTrue(run.indexOf("openOrNotify") in 1 until run.indexOf("sayThenOpen"))
    }
}
