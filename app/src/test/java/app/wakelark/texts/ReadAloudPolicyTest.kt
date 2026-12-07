package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudPolicyTest {
    @Test
    fun masterSwitchAndPerAppList() {
        assertTrue(ReadAloudPolicy.allowed(true, emptySet(), "a.b"))
        assertFalse(ReadAloudPolicy.allowed(false, emptySet(), "a.b"))
        assertFalse(ReadAloudPolicy.allowed(true, setOf("a.b"), "a.b"))
        assertTrue(ReadAloudPolicy.allowed(true, setOf("a.b"), "c.d"))
    }

    @Test
    fun theDenyListKeepsAppsNotShownInTheDialog() {
        // Shown: a, b, c. Previously off: a and z. The user ticks a and c: b goes off, a comes back on, z stays off.
        assertEquals(setOf("b", "z"), ReadAloudPolicy.appsOffAfter(setOf("a", "z"), listOf("a", "b", "c"), setOf("a", "c")))
        assertEquals(emptySet<String>(), ReadAloudPolicy.appsOffAfter(emptySet(), listOf("a"), setOf("a")))
    }
}
