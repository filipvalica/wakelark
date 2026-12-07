package app.wakelark.setup

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure rules in AppPermissions (2026-10-29); the Android-bound calls are checked on a device. */
class AppPermissionsTest {
    private val fine = Manifest.permission.ACCESS_FINE_LOCATION
    private val coarse = Manifest.permission.ACCESS_COARSE_LOCATION

    @Test
    fun fineLocationAlwaysAsksForCoarseToo() {
        // Android 12+ ignores a fine-only request from an app targeting 31+.
        assertEquals(listOf(fine, coarse), AppPermissions.withCoarse(listOf(fine)))
        assertEquals(listOf(fine, coarse), AppPermissions.withCoarse(listOf(fine, coarse)))
        assertEquals(listOf(coarse), AppPermissions.withCoarse(listOf(coarse)))
        assertEquals(emptyList<String>(), AppPermissions.withCoarse(emptyList()))
    }

    @Test
    fun oneDismissedDialogIsNotAPermanentRefusal() {
        assertFalse(AppPermissions.refusedFor(0))
        assertFalse(AppPermissions.refusedFor(1))
        assertTrue(AppPermissions.refusedFor(2))
        assertTrue(AppPermissions.refusedFor(3))
    }

    @Test
    fun upgradersAreAskedOnceMoreForThePhoneGroup() {
        // v32 was spent by installs that predate the ANSWER_PHONE_CALLS fix.
        assertTrue(AppPermissions.ASKED_PHONE != "phone_asked_v32")
        assertTrue(AppPermissions.CALLS.contains(Manifest.permission.ANSWER_PHONE_CALLS))
    }
}
