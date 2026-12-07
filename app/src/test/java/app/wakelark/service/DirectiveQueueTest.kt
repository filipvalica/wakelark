package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectiveQueueTest {
    @Test
    fun everyCommandRunsInOrder() {
        // Car test 2026-11-22 15:25: two tags in one reply, only the first ran.
        val q = DirectiveQueue()
        assertEquals("delete the 3:21 pm alarm", q.start(listOf("delete the 3:21 pm alarm", " delete the 3:22 pm alarm ")))
        assertEquals("delete the 3:22 pm alarm", q.next())
        assertNull(q.next())
    }

    @Test
    fun repeatsAndBlanksAreDroppedAndTheQueueIsCapped() {
        val q = DirectiveQueue()
        assertEquals("a", q.start(listOf("a", "", "a", "b", "c", "d", "e", "f", "g")))
        assertEquals(DirectiveQueue.MAX - 1, q.size)
        assertNull(DirectiveQueue().start(emptyList()))
    }

    @Test
    fun aNewRequestOrANewReplyEndsTheOldQueue() {
        val q = DirectiveQueue()
        q.start(listOf("a", "b", "c"))
        assertEquals(2, q.drop())
        assertNull(q.next())
        q.start(listOf("x", "y"))
        assertEquals("p", q.start(listOf("p")))
        assertNull(q.next())
    }
}
