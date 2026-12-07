package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class CommitEachTest {
    @Test fun aFailedWriteStaysPendingAndTheRestAreWritten() {
        val pending = mutableSetOf("a", "b", "c")
        val written = mutableListOf<String>()
        val failed = commitEach(pending, listOf("a", "b", "c", "d")) { if (it == "b") error("boom") else written += it }
        assertEquals(1, failed)
        assertEquals(listOf("a", "c"), written)
        assertEquals(setOf("b"), pending)
    }

    @Test fun theRetryWritesTheFailedOne() {
        val pending = mutableSetOf("b")
        var ok = false
        commitEach(pending, listOf("b")) { if (!ok) error("boom") }
        ok = true
        commitEach(pending, listOf("b")) { }
        assertEquals(emptySet<String>(), pending)
    }
}
