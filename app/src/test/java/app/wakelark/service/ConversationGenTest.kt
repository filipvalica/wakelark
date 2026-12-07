package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationGenTest {
    @Test fun aGuardedPostRunsWhileTheConversationIsTheSame() {
        val gen = ConversationGen()
        var ran = 0
        val post = gen.guard { ran++ }
        post()
        assertEquals(1, ran)
    }

    @Test fun aGuardedPostIsDroppedOnceTheConversationEnded() {
        val gen = ConversationGen()
        var ran = 0
        val post = gen.guard { ran++ }
        gen.bump()
        post()
        assertEquals(0, ran)
    }

    @Test fun aPostScheduledAfterTheEndStillRuns() {
        val gen = ConversationGen()
        gen.bump()
        var ran = 0
        gen.guard { ran++ }()
        assertEquals(1, ran)
    }

    @Test fun everyBumpStalesEveryEarlierPost() {
        val gen = ConversationGen()
        val seen = mutableListOf<Int>()
        val posts = (1..3).map { i -> gen.guard { seen += i }.also { gen.bump() } }
        posts.forEach { it() }
        assertTrue(seen.isEmpty())
    }

    @Test fun currentComparesTheCapturedValue() {
        val gen = ConversationGen()
        val g = gen.value
        assertTrue(gen.isCurrent(g))
        gen.bump()
        assertFalse(gen.isCurrent(g))
    }

    @Test fun asRunnableRunsTheLambda() {
        var n = 0
        val f: () -> Unit = { n++ }
        val r = f.asRunnable()
        r.run()
        assertEquals(1, n)
    }
}
