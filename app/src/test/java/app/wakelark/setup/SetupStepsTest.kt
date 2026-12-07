package app.wakelark.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The guided setup's step model (2026-10-29): which steps show, which hold, where Next goes. */
class SetupStepsTest {
    private val fresh = SetupStatus()
    private val allDone = SetupStatus(
        serverAddressValid = true, serverTested = true, nameValid = true, micGranted = true,
        notificationsGranted = true, listenerAccess = true, smsGranted = true, batteryExempt = true,
        isAssistant = true, wakeHeard = true,
    )

    @Test
    fun onlyTheServerAndTheMicrophoneAreRequired() {
        assertEquals(listOf(SetupStep.SERVER, SetupStep.MICROPHONE), SetupStep.entries.filter { it.required })
        assertEquals(listOf(SetupStep.SERVER, SetupStep.MICROPHONE), SetupFlow.missingRequired(fresh))
        assertEquals(emptyList<SetupStep>(), SetupFlow.missingRequired(allDone))
    }

    @Test
    fun requiredStepsHoldUntilDone() {
        assertTrue(SetupFlow.blocked(SetupStep.SERVER, fresh))
        assertTrue(SetupFlow.blocked(SetupStep.MICROPHONE, fresh))
        assertFalse(SetupFlow.blocked(SetupStep.SERVER, fresh.copy(serverAddressValid = true)))
        assertFalse(SetupFlow.blocked(SetupStep.MICROPHONE, fresh.copy(micGranted = true)))
    }

    @Test
    fun optionalStepsNeverHoldAndShowSkipUntilDone() {
        val optional = listOf(SetupStep.BACKGROUND, SetupStep.TEXTS, SetupStep.ASSISTANT, SetupStep.WAKE_TEST)
        for (step in optional) {
            assertFalse("$step blocked", SetupFlow.blocked(step, fresh))
            assertTrue("$step skip", SetupFlow.forwardIsSkip(step, fresh))
            assertFalse("$step skip when done", SetupFlow.forwardIsSkip(step, allDone))
        }
        // Information pages and required ones never say Skip.
        for (step in listOf(SetupStep.WELCOME, SetupStep.SERVER, SetupStep.MICROPHONE, SetupStep.DONE))
            assertFalse("$step", SetupFlow.forwardIsSkip(step, fresh))
    }

    @Test
    fun textsNeedBothReadingAndSending() {
        assertFalse(SetupFlow.isDone(SetupStep.TEXTS, fresh.copy(listenerAccess = true)))
        assertFalse(SetupFlow.isDone(SetupStep.TEXTS, fresh.copy(smsGranted = true)))
        assertTrue(SetupFlow.isDone(SetupStep.TEXTS, fresh.copy(listenerAccess = true, smsGranted = true)))
    }

    @Test
    fun anInvalidNameHoldsTheWakeTestPageButABlankOneDoesNot() {
        assertTrue(SetupFlow.blocked(SetupStep.WAKE_TEST, fresh.copy(nameValid = false)))
        assertFalse(SetupFlow.blocked(SetupStep.WAKE_TEST, fresh))
    }

    @Test
    fun guidedSetupIsEightStepsAndKeepsTheNameOnTheWakeTest() {
        assertEquals(listOf(SetupStep.WELCOME, SetupStep.SERVER, SetupStep.MICROPHONE, SetupStep.BACKGROUND,
            SetupStep.TEXTS, SetupStep.ASSISTANT, SetupStep.WAKE_TEST, SetupStep.DONE), SetupFlow.steps(fresh))
        // No separate name page, and nothing asks for the camera, calls or location any more.
        assertEquals(setOf("WELCOME", "SERVER", "MICROPHONE", "BACKGROUND", "TEXTS", "ASSISTANT", "WAKE_TEST", "DONE"),
            SetupStep.entries.map { it.name }.toSet())
    }

    @Test
    fun backgroundPageNeedsNotificationsAndBatteryWhereAndroidAsksForBoth() {
        assertFalse(SetupFlow.isDone(SetupStep.BACKGROUND, fresh))
        assertFalse(SetupFlow.isDone(SetupStep.BACKGROUND, fresh.copy(notificationsGranted = true)))
        assertFalse(SetupFlow.isDone(SetupStep.BACKGROUND, fresh.copy(batteryExempt = true)))
        assertTrue(SetupFlow.isDone(SetupStep.BACKGROUND, fresh.copy(notificationsGranted = true, batteryExempt = true)))
        // Android 12 and older have no notification permission: the battery ask alone finishes the page.
        assertTrue(SetupFlow.isDone(SetupStep.BACKGROUND, fresh.copy(notificationsApply = false, batteryExempt = true)))
        assertTrue(SetupStep.BACKGROUND in SetupFlow.steps(fresh.copy(notificationsApply = false)))
    }

    @Test
    fun untestedServerAsksBeforeLeaving() {
        assertTrue(SetupFlow.confirmBeforeLeaving(SetupStep.SERVER, fresh.copy(serverAddressValid = true)))
        assertFalse(SetupFlow.confirmBeforeLeaving(SetupStep.SERVER, fresh.copy(serverAddressValid = true, serverTested = true)))
        assertFalse(SetupFlow.confirmBeforeLeaving(SetupStep.MICROPHONE, fresh.copy(serverAddressValid = true)))
    }

    @Test
    fun nextAndBackWalkTheShownStepsOnly() {
        assertEquals(SetupStep.TEXTS, SetupFlow.next(SetupStep.BACKGROUND, fresh))
        assertEquals(SetupStep.BACKGROUND, SetupFlow.previous(SetupStep.TEXTS, fresh))
        assertEquals(SetupStep.BACKGROUND, SetupFlow.next(SetupStep.MICROPHONE, fresh))
        assertNull(SetupFlow.next(SetupStep.DONE, fresh))
        assertNull(SetupFlow.previous(SetupStep.WELCOME, fresh))
    }

    @Test
    fun positionCountsShownSteps() {
        assertEquals(1 to 8, SetupFlow.position(SetupStep.WELCOME, fresh))
        assertEquals(7 to 8, SetupFlow.position(SetupStep.WAKE_TEST, fresh))
        assertEquals(8 to 8, SetupFlow.position(SetupStep.DONE, fresh))
    }

    @Test
    fun wakeTestWaitsForTheMicrophone() {
        assertEquals(SetupStep.MICROPHONE, SetupFlow.waitingOn(SetupStep.WAKE_TEST, fresh))
        assertNull(SetupFlow.waitingOn(SetupStep.WAKE_TEST, fresh.copy(micGranted = true)))
        assertNull(SetupFlow.waitingOn(SetupStep.TEXTS, fresh))
    }

    @Test
    fun finishingSetupTurnsListeningOnOnlyForAFreshFirstRun() {
        assertTrue(SetupFlow.turnsListeningOn(setupDoneBefore = false, upgradedInstall = false))
        assertFalse(SetupFlow.turnsListeningOn(setupDoneBefore = true, upgradedInstall = false))
        assertFalse(SetupFlow.turnsListeningOn(setupDoneBefore = false, upgradedInstall = true))
    }

    @Test
    fun gateOpensSetupOnlyForAnInstallThatNeverSavedAnAddress() {
        // Fresh install, no build default; fresh install of a personal build (default not stored).
        assertTrue(SetupGate.shouldLaunch(setupDone = false, storedServerAddress = ""))
        // Upgrade with a saved address: straight to the chat.
        assertFalse(SetupGate.shouldLaunch(setupDone = false, storedServerAddress = "192.168.1.20:8091"))
        // Finished once: never again on its own, even with the address cleared later.
        assertFalse(SetupGate.shouldLaunch(setupDone = true, storedServerAddress = ""))
        // Whitespace is no address.
        assertTrue(SetupGate.shouldLaunch(setupDone = false, storedServerAddress = "  "))
    }
}
