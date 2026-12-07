package app.wakelark.settings

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechPrefsTest {
    @Test
    fun timeFollowsThePhoneUnlessSet() {
        assertEquals(true, SpeechPrefs.use24h(SpeechPrefs.SYSTEM, true))
        assertEquals(false, SpeechPrefs.use24h(SpeechPrefs.SYSTEM, false))
        assertEquals(false, SpeechPrefs.use24h(null, false))
        assertEquals(false, SpeechPrefs.use24h(SpeechPrefs.TIME_12, true))
        assertEquals(true, SpeechPrefs.use24h(SpeechPrefs.TIME_24, false))
        assertEquals(true, SpeechPrefs.use24h("garbage", true))
    }

    @Test
    fun unitsFollowThePhoneUnlessSet() {
        assertEquals("imperial", SpeechPrefs.units(SpeechPrefs.SYSTEM, "imperial"))
        assertEquals("metric", SpeechPrefs.units(SpeechPrefs.SYSTEM, "metric"))
        assertEquals("metric", SpeechPrefs.units(SpeechPrefs.METRIC, "imperial"))
        assertEquals("imperial", SpeechPrefs.units(SpeechPrefs.IMPERIAL, "metric"))
        assertEquals("metric", SpeechPrefs.units(null, "anything"))
    }

    @Test
    fun systemUnitsFromLocaleAndPlatformName() {
        assertEquals("imperial", SpeechPrefs.unitsForLocale(Locale("en", "US")))
        assertEquals("metric", SpeechPrefs.unitsForLocale(Locale("de", "DE")))
        assertEquals("metric", SpeechPrefs.unitsForLocale(Locale.ROOT))
        assertEquals("imperial", SpeechPrefs.unitsForSystemName("us"))
        assertEquals("imperial", SpeechPrefs.unitsForSystemName("UK"))
        assertEquals("metric", SpeechPrefs.unitsForSystemName("metric"))
        assertEquals(null, SpeechPrefs.unitsForSystemName("other"))
        assertEquals(null, SpeechPrefs.unitsForSystemName(null))
    }

    @Test
    fun headerIsTheAgreedContract() {
        assertEquals("x-prefs", SpeechPrefs.HEADER)
        assertEquals("time=12h;units=imperial;length=brief", SpeechPrefs.header(false, "imperial"))
        assertEquals("time=24h;units=metric;length=brief", SpeechPrefs.header(true, "metric"))
        assertEquals("time=24h;units=metric;length=brief", SpeechPrefs.header(true, "bogus"))
        assertEquals("time=12h;units=metric;length=podcast", SpeechPrefs.header(false, "metric", "podcast"))
        assertEquals("time=12h;units=metric;length=very_long", SpeechPrefs.header(false, "metric", "very_long"))
        assertEquals("time=12h;units=metric;length=brief", SpeechPrefs.header(false, "metric", "forever"))
    }

    @Test
    fun storedValuesAreCleaned() {
        assertEquals("system", SpeechPrefs.cleanTime(null))
        assertEquals("24h", SpeechPrefs.cleanTime("24h"))
        assertEquals("system", SpeechPrefs.cleanTime("25h"))
        assertEquals("imperial", SpeechPrefs.cleanUnits("imperial"))
        assertEquals("system", SpeechPrefs.cleanUnits("miles"))
    }
}
