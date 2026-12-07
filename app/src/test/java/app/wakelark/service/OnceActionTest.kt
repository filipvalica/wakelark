package app.wakelark.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnceActionTest {
    @Test fun runsOnceWhicheverPathComesFirst() {
        var n = 0
        val once = OnceAction { n++ }
        once.run(); once.run()
        assertEquals(1, n)
    }

    @Test fun spokenMediaKeyIsFlushedByBargeInAndGuarded() {
        val vs = SourceGuard.src("service/VoiceService.kt")
        val barge = SourceGuard.fn(SourceGuard.src("service/TalkOver.kt"), "onBargeIn")
        assertTrue(barge.contains("pendingMediaSend?.run()"))
        assertTrue(SourceGuard.fn(vs, "runMediaCommand").contains("send.run()"))
    }
}
