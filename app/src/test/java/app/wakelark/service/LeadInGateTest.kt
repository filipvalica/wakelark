package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeadInGateTest {
    @Test
    fun aShortFirstSentenceWaitsForTheNextOne() {
        val g = LeadInGate()
        assertEquals(emptyList<String>(), g.offer(listOf("Starting it.")))
        assertTrue(g.hasHeld)
        assertEquals(listOf("Starting it.", "The timer is set."), g.offer(listOf("The timer is set.")))
        assertFalse(g.hasHeld)
        assertEquals(listOf("More."), g.offer(listOf("More.")))
    }

    @Test
    fun aDirectiveDropsTheLeadIn() {
        val g = LeadInGate()
        g.offer(listOf("Starting it."))
        g.drop()
        assertEquals(emptyList<String>(), g.release())
        assertEquals(listOf("Later."), g.offer(listOf("Later.")))
    }

    @Test
    fun theEndOfTheReplyOrTheTimeoutReleasesIt() {
        val g = LeadInGate()
        g.offer(listOf("Yes."))
        assertEquals(listOf("Yes."), g.release())
        assertEquals(emptyList<String>(), g.release())
    }

    @Test
    fun longerFirstSentencesAreNeverHeld() {
        val g = LeadInGate()
        assertEquals(listOf("It is going to rain this afternoon."), g.offer(listOf("It is going to rain this afternoon.")))
        val h = LeadInGate()
        assertEquals(listOf("Yes.", "Rain today."), h.offer(listOf("Yes.", "Rain today.")))
        assertFalse(h.hasHeld)
        assertEquals(emptyList<String>(), LeadInGate().offer(emptyList()))
    }

    @Test
    fun onlyTheFirstBatchIsHeld() {
        val g = LeadInGate()
        assertEquals(listOf("A long enough second sentence here."), g.offer(listOf("A long enough second sentence here.")))
        assertEquals(listOf("Ok."), g.offer(listOf("Ok.")))
    }
}
