package app.wakelark.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SseDeltaParserTest {

    @Test
    fun parseOutputTextDeltaJson_plainStringDelta() {
        val json = """{"delta":"hello"}"""
        assertEquals("hello", SseDeltaParser.parseOutputTextDeltaJson(json))
    }

    @Test
    fun parseOutputTextDeltaJson_openAiStyle() {
        val json = """{"delta":{"content":[{"type":"output_text","text":"chunk"}]}}"""
        assertEquals("chunk", SseDeltaParser.parseOutputTextDeltaJson(json))
    }

    @Test
    fun parseOutputTextDeltaJson_wrongContentType_returnsNull() {
        val json = """{"delta":{"content":[{"type":"other","text":"x"}]}}"""
        assertNull(SseDeltaParser.parseOutputTextDeltaJson(json))
    }

    @Test
    fun parseOutputTextDeltaJson_blankString_returnsNull() {
        val json = """{"delta":""}"""
        assertNull(SseDeltaParser.parseOutputTextDeltaJson(json))
    }
}
