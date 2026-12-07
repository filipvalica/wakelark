package app.wakelark.setup

import app.wakelark.setup.JustInTime.Action
import app.wakelark.setup.JustInTime.Delivery
import org.junit.Assert.assertEquals
import org.junit.Test

class JustInTimeTest {
    @Test
    fun grantedNeedsNothing() = assertEquals(Action.NONE, JustInTime.decide(true, 5))

    @Test
    fun firstAndSecondRequestAskThenSettings() {
        assertEquals(Action.ASK, JustInTime.decide(false, 0))
        assertEquals(Action.ASK, JustInTime.decide(false, 1))
        assertEquals(Action.SETTINGS, JustInTime.decide(false, 2))
    }

    @Test
    fun screenOnlyWhenAndroidAllowsItElseNotification() {
        assertEquals(Delivery.SCREEN, JustInTime.delivery(true))
        assertEquals(Delivery.NOTIFICATION, JustInTime.delivery(false))
    }

    @Test
    fun onlyAndroidsOwnRefusalCountsAndAGrantResets() {
        assertEquals(1, JustInTime.refusalsAfter(0, JustInTime.Outcome.ANDROID_REFUSED))
        assertEquals(1, JustInTime.refusalsAfter(1, JustInTime.Outcome.NOT_NOW))
        assertEquals(0, JustInTime.refusalsAfter(2, JustInTime.Outcome.ALLOWED))
        // Two "Not now" never send the user to the app's settings.
        var n = 0
        repeat(3) { n = JustInTime.refusalsAfter(n, JustInTime.Outcome.NOT_NOW) }
        assertEquals(Action.ASK, JustInTime.decide(false, n))
    }

    @Test
    fun theQuestionReturnsAfterARestartUnlessAndroidsDialogIsUp() {
        assertEquals(true, JustInTime.showQuestion(false))
        assertEquals(false, JustInTime.showQuestion(true))
    }

    @Test
    fun everyFeatureHasItsOwnCounter() =
        assertEquals(JustInTime.Feature.entries.size, JustInTime.Feature.entries.map { it.prefKey }.toSet().size)
}
