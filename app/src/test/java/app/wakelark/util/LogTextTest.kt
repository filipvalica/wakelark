package app.wakelark.util

import app.wakelark.service.DirectiveResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogTextTest {
    private val long = "It is 9:41 in the morning in Springfield, and the weather is clear with a light wind from the north, about ten miles an hour, and it stays dry all day long today."

    @After fun reset() { LogText.testMode = { false } }

    @Test fun aLineIsCutShortOutsideTestMode() {
        LogText.testMode = { false }
        assertEquals(60, LogText.cut(long, 60).length)
    }

    @Test fun aLineIsLoggedWholeInTestMode() {
        LogText.testMode = { true }
        assertEquals(long, LogText.cut(long, 60))
    }

    @Test fun theResultLineKeepsTheWholeSentenceInTestMode() {
        assertTrue(DirectiveResult.line("time", true, long, whole = true).endsWith("all day long today.\""))
        assertFalse(DirectiveResult.line("time", true, long, whole = false).contains("all day long today."))
    }

    @Test fun onlyTextAndCallFlowsArePrivate() {
        assertFalse(LogText.isPrivate(textFlowIdle = true, callFlowIdle = true))
        assertTrue(LogText.isPrivate(textFlowIdle = false, callFlowIdle = true))
        assertTrue(LogText.isPrivate(textFlowIdle = true, callFlowIdle = false))
    }
}
