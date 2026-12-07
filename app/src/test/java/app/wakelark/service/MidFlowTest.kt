package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Test

class MidFlowTest {
    // callFlowBusy, textAwaiting, callCountdown, textCountdown -> active
    private val table = listOf(
        listOf(false, false, false, false) to false,
        listOf(true, false, false, false) to true,    // "Send it?", a choice, dictation
        listOf(false, true, false, false) to true,    // "Read it?", "Reply?"
        listOf(false, false, true, false) to true,    // "Calling Natalie." counting down
        listOf(false, false, false, true) to true,    // "Sending to Alex." counting down
        listOf(true, true, true, true) to true,
    )

    @Test fun midFlowTable() {
        table.forEach { (b, expected) -> assertEquals(b.toString(), expected, MidFlow.active(b[0], b[1], b[2], b[3])) }
    }
}
