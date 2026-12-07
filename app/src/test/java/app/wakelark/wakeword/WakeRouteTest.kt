package app.wakelark.wakeword

import org.junit.Assert.assertEquals
import org.junit.Test

class WakeRouteTest {
    @Test fun keyTable() {
        assertEquals("phone", WakeRoute.key(15, "none"))
        assertEquals("phone", WakeRoute.key(15, ""))
        assertEquals("phone+uconnect", WakeRoute.key(15, "Uconnect"))
        assertEquals("headset+uconnect", WakeRoute.key(7, "Uconnect"))
        assertEquals("phone+buds-fe", WakeRoute.key(15, "Buds FE"))
        assertEquals("phone+a-b+car-kit", WakeRoute.key(15, "A/B+Car kit"))
        assertEquals("unknown", WakeRoute.key(null, "none"))
        assertEquals("headset", WakeRoute.key(26, "none"))
    }

    @Test fun keyHasNoSeparatorsThatBreakTheProfileFile() {
        val k = WakeRoute.key(15, "Odd|name\nwith lines")
        assertEquals(false, k.contains('|') || k.contains('\n'))
    }

    @Test fun veryLongNamesAreCut() {
        assertEquals(true, WakeRoute.key(15, "x".repeat(200)).length <= "phone+".length + 40)
    }

    @Test fun spokenTable() {
        assertEquals("the phone mic alone", WakeRoute.spoken("phone"))
        assertEquals("the phone mic with uconnect connected", WakeRoute.spoken("phone+uconnect"))
        assertEquals("the headset mic with buds fe connected", WakeRoute.spoken("headset+buds-fe"))
        assertEquals("the microphone alone", WakeRoute.spoken("unknown"))
    }
}
