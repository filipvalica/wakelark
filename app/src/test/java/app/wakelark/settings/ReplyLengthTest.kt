package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReplyLengthTest {
    private fun src(path: String) = File("src/main/java/app/wakelark/$path").readText()
    private fun res(path: String) = File("src/main/res/$path").readText()

    @Test fun theSixStopsAreInOrderAndTheIdsNeverChange() {
        assertEquals(listOf("brief", "short", "medium", "long", "very_long", "podcast"), ReplyLength.entries.map { it.id })
        assertEquals(5, ReplyLength.LAST_INDEX)
        assertEquals(ReplyLength.BRIEF, ReplyLength.DEFAULT)
    }

    @Test fun sliderPositionsMapToStopsAndClamp() {
        val table = listOf(0 to ReplyLength.BRIEF, 1 to ReplyLength.SHORT, 2 to ReplyLength.MEDIUM, 3 to ReplyLength.LONG, 4 to ReplyLength.VERY_LONG, 5 to ReplyLength.PODCAST,
            -3 to ReplyLength.BRIEF, 9 to ReplyLength.PODCAST)
        for ((i, stop) in table) assertEquals("index $i", stop, ReplyLength.fromIndex(i))
        for (stop in ReplyLength.entries) assertEquals(stop, ReplyLength.fromIndex(ReplyLength.indexOf(stop)))
    }

    @Test fun storedIdsAreCleaned() {
        assertEquals(ReplyLength.MEDIUM, ReplyLength.fromId("medium"))
        assertEquals(ReplyLength.BRIEF, ReplyLength.fromId(null))
        assertEquals(ReplyLength.BRIEF, ReplyLength.fromId("forever"))
    }

    @Test fun headerValueIsTheStopId() {
        for (stop in ReplyLength.entries) assertEquals("length=${stop.id}", ReplyLength.header(stop))
        assertEquals("time=24h;units=imperial;length=long", SpeechPrefs.header(true, "imperial", ReplyLength.LONG.id))
    }

    @Test fun theRowShowsTheLabelAndTheSpokenLength() {
        assertEquals("Brief, a sentence or two", ReplyLength.BRIEF.summary)
        assertEquals("Medium, about 2 minutes", ReplyLength.MEDIUM.summary)
        assertEquals("Podcast, 30 to 60 minutes", ReplyLength.PODCAST.summary)
    }

    @Test fun stepsStopAtTheEnds() {
        assertEquals(ReplyLength.SHORT, ReplyLength.step(ReplyLength.BRIEF, 1))
        assertEquals(ReplyLength.LONG, ReplyLength.step(ReplyLength.VERY_LONG, -1))
        assertNull(ReplyLength.step(ReplyLength.PODCAST, 1))
        assertNull(ReplyLength.step(ReplyLength.BRIEF, -1))
    }

    @Test fun stopsAreFoundByTheWordsPeopleSay() {
        assertEquals(ReplyLength.VERY_LONG, ReplyLength.fromWords("very long"))
        assertEquals(ReplyLength.VERY_LONG, ReplyLength.fromWords("Very Long"))
        assertEquals(ReplyLength.PODCAST, ReplyLength.fromWords("podcast"))
        assertEquals(ReplyLength.PODCAST, ReplyLength.fromWords("the longest"))
        assertEquals(ReplyLength.BRIEF, ReplyLength.fromWords("one sentence"))
        assertNull(ReplyLength.fromWords("banana"))
        assertNull(ReplyLength.fromWords(null))
    }

    @Test fun spokenCommandTable() {
        val table: List<Pair<String, ReplyLengthCommand?>> = listOf(
            "set reply length to medium" to ReplyLengthCommand.SetTo(ReplyLength.MEDIUM),
            "Set the reply length to podcast." to ReplyLengthCommand.SetTo(ReplyLength.PODCAST),
            "change reply length to very long" to ReplyLengthCommand.SetTo(ReplyLength.VERY_LONG),
            "set my answer length to short please" to ReplyLengthCommand.SetTo(ReplyLength.SHORT),
            "reply length brief" to ReplyLengthCommand.SetTo(ReplyLength.BRIEF),
            "set replies to long" to ReplyLengthCommand.SetTo(ReplyLength.LONG),
            "set reply length to longer" to ReplyLengthCommand.Step(1),
            "make replies longer" to ReplyLengthCommand.Step(1),
            "Make the replies a bit longer please" to ReplyLengthCommand.Step(1),
            "make your answers shorter" to ReplyLengthCommand.Step(-1),
            "can you make answers shorter" to ReplyLengthCommand.Step(-1),
            "longer replies" to ReplyLengthCommand.Step(1),
            "I'd like shorter answers" to ReplyLengthCommand.Step(-1),
            "make responses more detailed" to ReplyLengthCommand.Step(1),
            // not this setting: a one-off request for this answer, or something else entirely
            "give me a longer answer" to null,
            "make it shorter" to null,
            "give me a ten minute rundown" to null,
            "set reply length to banana" to null,
            "open reply length settings" to null,
            "set a timer for five minutes" to null,
            "what is my reply length" to null,
            "" to null,
        )
        for ((said, want) in table) assertEquals(said, want, ReplyLengthCommand.parse(said))
    }

    @Test fun repliesSayWhatChanged() {
        assertEquals(ReplyLength.MEDIUM to "Reply length is now Medium, about 2 minutes.", ReplyLengthCommand.reply(ReplyLengthCommand.SetTo(ReplyLength.MEDIUM), ReplyLength.BRIEF))
        assertEquals(ReplyLength.MEDIUM to "Reply length is already Medium, about 2 minutes.", ReplyLengthCommand.reply(ReplyLengthCommand.SetTo(ReplyLength.MEDIUM), ReplyLength.MEDIUM))
        assertEquals(ReplyLength.LONG to "Reply length is now Long, about 5 minutes.", ReplyLengthCommand.reply(ReplyLengthCommand.Step(1), ReplyLength.MEDIUM))
        assertEquals(ReplyLength.PODCAST to "Replies are already as long as they go, Podcast, 30 to 60 minutes.", ReplyLengthCommand.reply(ReplyLengthCommand.Step(1), ReplyLength.PODCAST))
        assertEquals(ReplyLength.BRIEF to "Replies are already as short as they go, Brief, a sentence or two.", ReplyLengthCommand.reply(ReplyLengthCommand.Step(-1), ReplyLength.BRIEF))
    }

    @Test fun theSettingIsInTheCatalogTheLayoutTheManagerAndTheService() {
        val catalog = src("settings/SettingsCatalog.kt")
        val row = catalog.lines().first { it.trimStart().startsWith("row(\"reply_length\"") }
        assertTrue(row.contains("SettingsPage.SPEECH") && row.contains("R.id.row_reply_length") && row.contains("sm.getReplyLength().summary"))
        assertTrue("sent to the assistant like the other rows", !row.contains("inState = false"))
        val layout = res("layout/settings_page_speech.xml")
        assertTrue("row_reply_length missing", layout.contains("@+id/row_reply_length"))
        val block = layout.substringAfter("@+id/row_reply_length", "").substringBefore("/>")
        assertTrue(block.contains("sliderFrom=\"0\"") && block.contains("sliderTo=\"${ReplyLength.LAST_INDEX}\"") && block.contains("sliderStep=\"1\""))
        val sm = src("settings/SettingsManager.kt")
        assertTrue(sm.contains("SpeechPrefs.header(is24Hour(), resolvedUnits(), getReplyLength().id)"))
        assertTrue(sm.contains("KEY_REPLY_LENGTH = \"pref_reply_length\""))
        val sa = src("settings/SettingsActivity.kt")
        assertTrue(sa.contains("setReplyLength(ReplyLength.fromIndex("))
        assertTrue(src("service/VoiceService.kt").contains("ReplyLengthCommand.parse(parseText)"))
    }

    @Test fun theCatalogStaysUnderTheStateCap() {
        val rows = CatalogRows.keys().size
        assertTrue("catalog regex found only $rows rows", rows > 40)
        assertTrue("$rows rows", rows < app.wakelark.state.PhoneState.MAX_SETTINGS)
    }

    @Test fun theSettingsSnapshotCarriesTheValue() {
        val setting = app.wakelark.state.PhoneState.Setting("reply_length", "Reply length", "Sounds & voice", ReplyLength.PODCAST.summary)
        val input = app.wakelark.state.PhoneState.Input("v57", emptyList(), emptySet(), "", "12h", "metric", "confirm", emptyList(), "phone", listOf(setting))
        val a = org.json.JSONObject(app.wakelark.state.PhoneState.build(input).body).getJSONArray("settings")
        assertEquals("reply_length", a.getJSONObject(0).getString("key"))
        assertEquals("Podcast, 30 to 60 minutes", a.getJSONObject(0).getString("value"))
        assertNotNull(a.getJSONObject(0).getString("page"))
    }

    @Test fun theInfoTextKeepsTheOwnersRulesAndHasNoEmDash() {
        val xml = res("values/strings.xml")
        val info = Regex("""<string name="reply_length_info">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).find(xml)!!.groupValues[1]
        assertTrue(info.contains("always wins") && info.contains("no setting cuts an answer off"))
        assertFalse(info.contains('—'))
    }
}
