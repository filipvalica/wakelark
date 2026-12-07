package app.wakelark.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechNormalizerTest {
    private fun n12(s: String) = SpeechNormalizer.normalize(s, use24h = false)
    private fun n24(s: String) = SpeechNormalizer.normalize(s, use24h = true)

    @Test
    fun timesIn12HourMode() {
        val rows = listOf(
            "It is 6:44 PM now" to "It is 6 44 PM now",
            "at 6:00 PM" to "at 6 PM",
            "at 6:05 pm" to "at 6 05 PM",
            "at 6:44 p.m." to "at 6 44 PM.",
            "at 18:44" to "at 6 44 PM",
            "at 18:00" to "at 6 PM",
            "at 00:30" to "at 12 30 AM",
            "at 09:15" to "at 9 15 AM",
            "at 12:00 PM" to "at 12 PM",
            "at 12:10 AM" to "at 12 10 AM",
            // No am or pm and an hour of 1 to 12: could be a duration or a score, only the colon goes.
            "a 1:30 run" to "a 1 30 run",
            "10:30-11:00 AM" to "10 30 to 11 AM",
            "from 9:00 AM to 5:30 PM" to "from 9 AM to 5 30 PM",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
    }

    @Test
    fun timesIn24HourMode() {
        val rows = listOf(
            "at 18:44" to "at eighteen forty-four",
            "at 6:44 PM" to "at eighteen forty-four",
            "at 18:00" to "at eighteen hundred",
            "at 6:00 AM" to "at zero six hundred",
            "at 00:05" to "at zero zero zero five",
            "at 00:00" to "at zero hundred",
            "at 09:30" to "at zero nine thirty",
            "at 18:05" to "at eighteen zero five",
            "at 7:30" to "at seven thirty",
            "at 12:00 PM" to "at twelve hundred",
        )
        for ((input, want) in rows) assertEquals(input, want, n24(input))
    }

    @Test
    fun amPmWithDotsIsNotReadAsLetters() {
        val rows = listOf(
            "Set for 1 p.m. today" to "Set for 1 PM today",
            "Set for 1 p.m." to "Set for 1 PM.",
            "at 3 p.m. Then rest." to "at 3 PM. Then rest.",
            "at 3 pm, then" to "at 3 PM, then",
            "at 9 a.m." to "at 9 AM.",
            "at 9am sharp" to "at 9 AM sharp",
            "at 6:44 p.m. tomorrow" to "at 6 44 PM tomorrow",
            "at 12 a.m." to "at 12 AM.",
            "at 13 PM" to "at 1 PM",
            "at 6:05 p.m." to "at 6 05 PM.",
            "I am at 5 meters" to "I am at 5 meters",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
        assertEquals("at thirteen hundred.", n24("at 1 p.m."))
        assertEquals("at zero nine hundred today", n24("at 9 a.m. today"))
    }

    @Test
    fun notATimeIsLeftAlone() {
        assertEquals("Ratio 3:1", n12("Ratio 3:1"))
        assertEquals("1:2:3", n12("1:2:3"))
        assertEquals("at 25:61", n12("at 25:61"))
        assertEquals("1:30:15 left", n12("1:30:15 left"))
        assertEquals("Note: remember", n12("Note: remember"))
    }

    @Test
    fun datesAndFractions() {
        val rows = listOf(
            "on 10/29" to "on October 29",
            "on 10/29." to "on October 29.",
            "by 3/15/2027" to "by March 15 2027",
            "by 3/15/27" to "by March 15 2027",
            "1/2 a cup" to "one half a cup",
            "3/4 of the way" to "three quarters of the way",
            "24/7 support" to "24/7 support",
            "13/40" to "13/40",
            "and/or" to "and/or",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
    }

    @Test
    fun decimalsAndPercent() {
        val rows = listOf(
            "2.5 miles" to "2 point 5 miles",
            "about 3.14159 units" to "about 3 point 1 4 1 5 9 units",
            "0.5 inch" to "0 point 5 inch",
            "up 3.5%" to "up 3 point 5%",
            "ends at 5." to "ends at 5.",
            "version 1.2.3" to "version 1.2.3",
            "1,187.43 total" to "1,187 point 4 3 total",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
    }

    @Test
    fun ranges() {
        val rows = listOf(
            "5-10 minutes" to "5 to 10 minutes",
            "wait 5 - 10 minutes." to "wait 5 to 10 minutes.",
            "2.5-3 miles" to "2 point 5 to 3 miles",
            "555-555-0199" to "555-555-0199",
            "555-1234" to "555-1234",
            "COVID-19" to "COVID-19",
            "2026-10-29" to "2026-10-29",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
    }

    @Test
    fun money() {
        val rows = listOf(
            "costs \$5" to "costs 5 dollars",
            "costs \$1." to "costs 1 dollar.",
            "costs \$5.00" to "costs 5 dollars",
            "costs \$5.50" to "costs 5 dollars and 50 cents",
            "costs \$0.99" to "costs 99 cents",
            "costs \$1,187.43" to "costs 1,187 dollars and 43 cents",
            "worth \$2.5 million" to "worth 2 point 5 million dollars",
            "worth \$3 billion" to "worth 3 billion dollars",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
    }

    @Test
    fun temperatures() {
        val rows = listOf(
            "72°F today" to "72 degrees Fahrenheit today",
            "72 °F" to "72 degrees Fahrenheit",
            "21°C" to "21 degrees Celsius",
            "-5°C tonight" to "minus 5 degrees Celsius tonight",
            "about 72° and sunny" to "about 72 degrees and sunny",
            "98.6°F" to "98 point 6 degrees Fahrenheit",
            "5-10°F" to "5 to 10 degrees Fahrenheit",
        )
        for ((input, want) in rows) assertEquals(input, want, n12(input))
    }

    @Test
    fun plainTextPassesThrough() {
        val s = "Take the second exit, then turn left."
        assertEquals(s, n12(s))
        assertEquals("", n12(""))
    }

    @Test
    fun curlyApostropheBecomesStraight() {
        assertEquals("we'll go", n12("we’ll go"))
    }
}
