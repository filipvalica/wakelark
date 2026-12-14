package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyMicTraceTest {
    @Test fun aShortArmSaysNothing() {
        val t = ReplyMicTrace(8f)
        repeat(9) { assertNull(t.add(-50f, 8f, "phone")) }
        assertNull(t.line("phone"))
    }

    @Test fun theLineNamesLengthGainAndEachSecondsPeakWithItsGain() {
        val t = ReplyMicTrace(8.2f)
        repeat(10) { t.add(-55f, 9f, "phone+buds") }
        repeat(10) { i -> t.add(if (i == 4) -41f else -56f, 15f, "phone+buds") }
        repeat(5) { t.add(-30f, 23.1f, "phone+buds") }   // a part second is counted in the length, not in the list
        assertEquals(
            "Reply mic, no wake: 2.5 s, wake gain 8.2 -> 23.1 dB, peak@gain per second -55@9 -41@15 dBFS@dB (seconds 1-2), phone+buds",
            t.line("phone+buds"))
    }

    @Test fun aLongArmWritesEverySecondOnce() {
        // A phrase said 4 s into a 65 s reply must still be in the log when the reply ends.
        val t = ReplyMicTrace(7.7f)
        val lines = ArrayList<String>()
        repeat(65 * ReplyMicTrace.CHUNKS_PER_S + 3) { i ->
            val second = i / ReplyMicTrace.CHUNKS_PER_S + 1
            t.add(if (second == 5) -33f else -60f, 24f, "phone")?.let { lines.add(it) }
        }
        lines.add(t.line("phone")!!)
        assertEquals(4, lines.size)
        assertEquals(true, lines[0].startsWith("Reply mic, no wake so far: 20.0 s, wake gain 7.7 -> 24.0 dB, peak@gain per second -60@24 -60@24 -60@24 -60@24 -33@24 -60@24"))
        assertEquals(true, lines[0].endsWith("dBFS@dB (seconds 1-20), phone"))
        assertEquals(true, lines[1].contains("no wake so far: 40.0 s") && lines[1].endsWith("(seconds 21-40), phone"))
        assertEquals(true, lines[2].contains("no wake so far: 60.0 s") && lines[2].endsWith("(seconds 41-60), phone"))
        assertEquals(true, lines[3].startsWith("Reply mic, no wake: 65.3 s,") && lines[3].endsWith("(seconds 61-65), phone"))
        assertEquals("the loud second is in the first line only", 1, lines.count { it.contains("-33@") })
    }

    @Test fun anArmThatEndsOnAWindowEdgeStillWritesItsLastLine() {
        val t = ReplyMicTrace(0f)
        var soFar: String? = null
        repeat(20 * ReplyMicTrace.CHUNKS_PER_S + 4) { t.add(-60f, 24f, "phone")?.let { soFar = it } }
        assertEquals(true, soFar!!.endsWith("(seconds 1-20), phone"))
        assertEquals("Reply mic, no wake: 20.4 s, wake gain 0.0 -> 24.0 dB, phone", t.line("phone"))
    }
}
