package app.wakelark.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DiagLevelTest {
    private var saved = AppLogger.logLevel

    @Before fun clear() { AppLogger.clearLogBuffer() }
    @After fun restore() { AppLogger.logLevel = saved; AppLogger.clearLogBuffer() }

    @Test
    fun storedValuesCarryOver() {
        val cases = mapOf(3 to DiagLevel.VERBOSE, 2 to DiagLevel.NORMAL, 1 to DiagLevel.ERRORS_ONLY,
            0 to DiagLevel.ERRORS_ONLY, -1 to DiagLevel.ERRORS_ONLY, 9 to DiagLevel.VERBOSE)
        for ((stored, want) in cases) assertEquals("stored $stored", want, DiagLevel.fromStored(stored))
    }

    @Test
    fun levelsKeepWhatTheyShould() {
        // level -> (debug, info, warn, error)
        val table = mapOf(
            DiagLevel.VERBOSE to listOf(true, true, true, true),
            DiagLevel.NORMAL to listOf(false, true, true, true),
            DiagLevel.ERRORS_ONLY to listOf(false, false, true, true),
        )
        val kinds = listOf(LogBuffer.Level.DEBUG, LogBuffer.Level.INFO, LogBuffer.Level.WARN, LogBuffer.Level.ERROR)
        for ((level, want) in table) for ((i, k) in kinds.withIndex()) assertEquals("$level $k", want[i], level.keeps(k))
    }

    @Test
    fun labelsAreThePlainWords() {
        assertEquals(listOf("Verbose", "Normal", "Errors only"), DiagLevel.entries.map { it.label })
    }

    private fun logAll() {
        AppLogger.d("T", "debug line")
        AppLogger.i("T", "info line")
        AppLogger.w("T", "warn line")
        AppLogger.e("T", "error line")
    }

    private fun kept() = AppLogger.buffer.getAll().map { it.message }

    @Test
    fun appLoggerHonoursEachLevel() {
        for (level in DiagLevel.entries) {
            AppLogger.clearLogBuffer()
            AppLogger.logLevel = level.level
            logAll()
            val lines = kept()
            assertEquals("${level.label} debug", level.keeps(LogBuffer.Level.DEBUG), "debug line" in lines)
            assertEquals("${level.label} info", level.keeps(LogBuffer.Level.INFO), "info line" in lines)
            assertTrue("${level.label} keeps warnings", "warn line" in lines)
            assertTrue("${level.label} keeps errors", "error line" in lines)
        }
    }

    @Test
    fun oldNoneAndErrorValuesStillKeepErrorsAndWarnings() {
        for (old in listOf(AppLogger.NONE, AppLogger.ERROR)) {
            AppLogger.clearLogBuffer()
            AppLogger.logLevel = old
            logAll()
            assertFalse(old.toString(), "info line" in kept())
            assertTrue(old.toString(), "warn line" in kept() && "error line" in kept())
        }
    }
}
