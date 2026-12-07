package app.wakelark.timers

import org.junit.Assert.assertEquals
import org.junit.Test

class AnnounceGateTest {
    @Test fun announceGateOrder() {
        // turn in flight, mid-flow, reply flow open, mid-sentence -> the first that holds wins
        val rows = listOf(
            listOf(false, false, false, false) to AnnounceGate.Wait.NONE,
            listOf(true, true, true, true) to AnnounceGate.Wait.TURN,
            listOf(false, true, true, true) to AnnounceGate.Wait.FLOW,
            listOf(false, false, true, true) to AnnounceGate.Wait.REPLY,
            listOf(false, false, false, true) to AnnounceGate.Wait.SENTENCE,
        )
        rows.forEach { (r, want) -> assertEquals(r.toString(), want, AnnounceGate.wait(r[0], r[1], r[2], r[3])) }
    }
}
