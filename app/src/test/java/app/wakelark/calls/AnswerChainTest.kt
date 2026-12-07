package app.wakelark.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerChainTest {
    private val tried = mutableListOf<String>()
    private var ringing = true
    private var result: String? = "unset"

    private fun chain(vararg ways: Pair<String, () -> Boolean>) =
        AnswerChain(ways.toList(), { ringing }, { _, f -> f() }, done = { result = it })

    private fun way(name: String, answers: Boolean = false, throws: Boolean = false): Pair<String, () -> Boolean> = name to {
        tried += name
        if (throws) throw SecurityException("not allowed")
        if (answers) ringing = false
        true
    }

    @Test
    fun aRefusedPermissionFallsThroughToTheNextWay() {
        chain(way("telecom", throws = true), way("headset", answers = true), way("notification")).start()
        assertEquals(listOf("telecom", "headset"), tried)
        assertEquals("headset", result)
    }

    @Test
    fun aWayThatClaimsSuccessButLeavesItRingingIsNotTrusted() {
        // 2026-10-27 19:21:47: the notification button "worked" and the phone kept ringing.
        chain(way("telecom"), way("headset"), way("notification")).start()
        assertEquals(listOf("telecom", "headset", "notification"), tried)
        assertNull(result)
    }

    @Test
    fun theFirstWayThatStopsTheRingWins() {
        chain(way("telecom", answers = true), way("headset")).start()
        assertEquals(listOf("telecom"), tried)
        assertEquals("telecom", result)
    }

    @Test
    fun aWayWithNothingToPressIsSkippedWithoutWaiting() {
        chain("notification" to { false }, way("headset", answers = true)).start()
        assertEquals("headset", result)
    }
}
