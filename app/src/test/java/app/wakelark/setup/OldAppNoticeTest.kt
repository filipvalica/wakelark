package app.wakelark.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OldAppNoticeTest {
    @Test
    fun showsOnlyWhenTheOldAppIsInstalled() {
        assertTrue(OldAppNotice.shouldShow(true, "app.wakelark"))
        assertFalse(OldAppNotice.shouldShow(false, "app.wakelark"))
        assertFalse(OldAppNotice.shouldShow(true, OldAppNotice.OLD_PACKAGE))
        assertEquals("com.isaacvoice.app", OldAppNotice.OLD_PACKAGE)
    }
}
