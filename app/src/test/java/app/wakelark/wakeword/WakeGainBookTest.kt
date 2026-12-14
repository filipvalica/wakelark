package app.wakelark.wakeword

import app.wakelark.wakeword.WakeGainBook.Profile
import app.wakelark.wakeword.WakeGainBook.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakeGainBookTest {
    private val t0 = 1_000_000L

    @Test fun unknownSetupStartsAtZero() {
        val s = WakeGainBook().startGain("phone", t0)
        assertEquals(0f, s.gainDb, 0f)
        assertEquals(Source.DEFAULT, s.source)
    }

    @Test fun anArmsGainIsTheNextArmsStart() {
        val b = WakeGainBook()
        b.remember("headset+car", 17.5f, chunks = 80, nowMs = t0)
        val s = b.startGain("headset+car", t0 + 5_000)
        assertEquals(17.5f, s.gainDb, 0f)
        assertEquals(Source.CARRIED, s.source)
        assertEquals("another setup is separate", 0f, b.startGain("phone", t0 + 5_000).gainDb, 0f)
    }

    @Test fun carriedGainExpiresButTheCalibrationStays() {
        val b = WakeGainBook(ttlMs = 60_000)
        b.setProfile(Profile("phone", 6f, -50f, -26f, t0))
        b.remember("phone", 12f, 100, t0)   // setProfile came first, so this is newer
        assertEquals(Source.CARRIED, b.startGain("phone", t0 + 30_000).source)
        val later = b.startGain("phone", t0 + 120_000)
        assertEquals(Source.CALIBRATED, later.source)
        assertEquals(6f, later.gainDb, 0f)
    }

    @Test fun aFreshCalibrationBeatsAnOlderCarriedGain() {
        val b = WakeGainBook()
        b.remember("phone", 20f, 100, t0)
        b.setProfile(Profile("phone", 8f, -50f, -28f, t0 + 1))
        assertEquals(8f, b.startGain("phone", t0 + 2).gainDb, 0f)
    }

    @Test fun shortArmsAreNotRemembered() {
        val b = WakeGainBook()
        b.remember("phone", 15f, chunks = WakeGainBook.MIN_CHUNKS - 1, nowMs = t0)
        assertEquals(Source.DEFAULT, b.startGain("phone", t0).source)
        b.remember("phone", Float.NaN, 500, t0)
        assertEquals(Source.DEFAULT, b.startGain("phone", t0).source)
    }

    @Test fun profilesRoundTrip() {
        val b = WakeGainBook()
        b.setProfile(Profile("phone", 6.5f, -48.2f, -26.4f, 123L))
        b.setProfile(Profile("headset+buds", 19f, -61f, -41f, 456L))
        val c = WakeGainBook()
        c.load(b.dump())
        assertEquals(listOf("phone", "headset+buds"), c.profileKeys())
        assertEquals(19f, c.profile("headset+buds")!!.gainDb, 0.01f)
        assertEquals(-48.2f, c.profile("phone")!!.floorDb, 0.01f)
        assertEquals(456L, c.profile("headset+buds")!!.atMs)
    }

    @Test fun loadDropsBrokenLines() {
        val b = WakeGainBook()
        b.load("phone|6.0|-50|-26|1\\nnonsense\\n|1|2|3|4\\ncar|x|1|2|3\\ncar2|99|1|2|3\\ngood|3|1|2|3".replace("\\n", "\n"))
        assertEquals(listOf("phone", "good"), b.profileKeys())
        b.load(null)
        assertEquals(emptyList<String>(), b.profileKeys())
    }

    @Test fun onlyTheNewestProfilesAreKept() {
        val b = WakeGainBook()
        for (i in 1..20) b.setProfile(Profile("s$i", 1f, 0f, 0f, i.toLong()))
        assertEquals(WakeGainBook.MAX_PROFILES, b.profileKeys().size)
        assertNull(b.profile("s1"))
        assertEquals("s20", b.profileKeys().last())
    }

    @Test fun armLineNamesSetupGainAndSource() {
        val b = WakeGainBook()
        assertEquals("Wake gain: headset+car 17.5 dB (carried)", b.armLine("headset+car", WakeGainBook.Start(17.5f, Source.CARRIED)))
        assertEquals("Wake gain: phone 0.0 dB (default)", b.armLine("phone", WakeGainBook.Start(0f, Source.DEFAULT)))
    }

    @Test fun theReplyMicCarriesItsOwnGain() {
        val b = WakeGainBook()
        b.remember("phone", 8f, 100, t0)
        val first = b.startGain("phone", t0 + 1_000, overReply = true)
        assertEquals("with nothing learned over a reply it starts where the wake mic is", 8f, first.gainDb, 0f)
        assertEquals(Source.CARRIED, first.source)
        b.remember("phone", 23f, 100, t0 + 2_000, overReply = true)
        val next = b.startGain("phone", t0 + 3_000, overReply = true)
        assertEquals(23f, next.gainDb, 0f)
        assertEquals(Source.CARRIED_REPLY, next.source)
        assertEquals("the idle wake arm does not inherit the reply mic's gain", 8f, b.startGain("phone", t0 + 3_000).gainDb, 0f)
        assertEquals("the Devices page shows the wake mic's value", 8f, b.learnedDb("phone")!!, 0f)
    }

    @Test fun theReplyMicGainExpiresAndFallsBack() {
        val b = WakeGainBook(ttlMs = 60_000)
        b.setProfile(Profile("phone", 6f, -50f, -26f, t0))
        b.remember("phone", 23f, 100, t0, overReply = true)
        assertEquals(Source.CARRIED_REPLY, b.startGain("phone", t0 + 30_000, overReply = true).source)
        val later = b.startGain("phone", t0 + 120_000, overReply = true)
        assertEquals(Source.CALIBRATED, later.source)
        assertEquals(6f, later.gainDb, 0f)
    }

    @Test fun calibrationAndResetClearTheReplyMicGainToo() {
        val b = WakeGainBook()
        b.remember("headset+car", 23f, 100, t0, overReply = true)
        b.setProfile(Profile("headset+car", 9f, -50f, -28f, t0 + 1))
        assertEquals(Source.CALIBRATED, b.startGain("headset+car", t0 + 2, overReply = true).source)
        b.remember("headset+car", 22f, 100, t0 + 3, overReply = true)
        assertEquals(1, b.clearDevice("car"))
        assertEquals(Source.DEFAULT, b.startGain("headset+car", t0 + 4, overReply = true).source)
    }

    @Test fun armLineSaysWhenItIsTheReplyMic() {
        val b = WakeGainBook()
        assertEquals("Wake gain: phone 23.0 dB (carried, reply mic)", b.armLine("phone", WakeGainBook.Start(23f, Source.CARRIED_REPLY), overReply = true))
        assertEquals("Wake gain: phone 8.0 dB (carried from the wake mic, reply mic)", b.armLine("phone", WakeGainBook.Start(8f, Source.CARRIED), overReply = true))
        assertEquals("Wake gain: phone 0.0 dB (default, reply mic)", b.armLine("phone", WakeGainBook.Start(0f, Source.DEFAULT), overReply = true))
    }
}
