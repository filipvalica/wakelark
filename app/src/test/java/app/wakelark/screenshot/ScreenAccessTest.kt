package app.wakelark.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenAccessTest {
    private val pkg = "app.wakelark"
    private val cls = "app.wakelark.screenshot.ScreenshotService"

    @Test
    fun listedInTheEnabledServicesString() {
        assertTrue(ScreenAccess.isListed("app.wakelark/app.wakelark.screenshot.ScreenshotService", pkg, cls))
        assertTrue(ScreenAccess.isListed("app.wakelark/.screenshot.ScreenshotService", pkg, cls))
        assertTrue(ScreenAccess.isListed("com.other/com.other.A:app.wakelark/.screenshot.ScreenshotService:com.x/.B", pkg, cls))
    }

    @Test
    fun notListed() {
        assertFalse(ScreenAccess.isListed(null, pkg, cls))
        assertFalse(ScreenAccess.isListed("", pkg, cls))
        assertFalse(ScreenAccess.isListed("com.other/com.other.A", pkg, cls))
        assertFalse(ScreenAccess.isListed("app.wakelark/.texts.Other", pkg, cls))
        assertFalse(ScreenAccess.isListed("app.wakelark.debug/.screenshot.ScreenshotService", pkg, cls))
    }

    @Test
    fun notAllowedIsSaidOnceInFull() {
        assertEquals("I need screen access first. Open Wakelark settings, Permissions.", ScreenAccess.notAllowedLine("Wakelark", false))
        assertEquals("Screen access is still off.", ScreenAccess.notAllowedLine("Wakelark", true))
    }

    @Test
    fun noEmDashes() {
        for (s in listOf(ScreenAccess.FAILED, ScreenAccess.UNSUPPORTED, ScreenAccess.notAllowedLine("X", false))) assertFalse(s.contains('—'))
    }

    @Test
    fun noScreenshotWithoutAServerToSendItTo() {
        assertEquals(ScreenAccess.NO_SERVER, ScreenAccess.sendBlocker(""))
        assertEquals(ScreenAccess.NO_SERVER, ScreenAccess.sendBlocker("   "))
        assertEquals(null, ScreenAccess.sendBlocker("https://example.com"))
        assertFalse(ScreenAccess.NO_SERVER.contains("\u2014"))
    }

    @Test fun withServiceAddsOnceAndKeepsOthers() {
        val me = "app.wakelark/app.wakelark.screenshot.ScreenshotService"
        assertEquals(me, ScreenAccess.withService(null, me))
        assertEquals(me, ScreenAccess.withService("", me))
        assertEquals("com.other/.A:$me", ScreenAccess.withService("com.other/.A", me))
        assertEquals("com.other/.A:$me", ScreenAccess.withService("com.other/.A:$me", me))
        assertEquals("com.other/.A:$me", ScreenAccess.withService(" com.other/.A :: ", me))
    }
}
