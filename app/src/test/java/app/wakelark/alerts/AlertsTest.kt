package app.wakelark.alerts

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertsTest {
    private val now = 1_800_000_000L
    private fun a(id: String, ago: Long, text: String = "Backup failed", opts: List<String> = emptyList()) =
        Alert(id, now - ago, text, "backup.sh", if (opts.isEmpty()) null else "q$id", opts)

    @Test fun mergeKeepsOnePerIdNewestFirstAndAWeek() {
        val kept = listOf(a("1", 100), a("old", Alerts.KEEP_S + 1))
        val out = Alerts.merge(kept, listOf(a("2", 10), a("1", 100, "changed")), now)
        assertEquals(listOf("2", "1"), out.map { it.id })
        assertEquals("changed", out[1].text)
    }

    @Test fun onlyFreshAlertsAreSpoken() {
        assertNull(Alerts.spokenLine(listOf(a("1", Alerts.FRESH_S + 1)), now))
        assertEquals("Alert: Backup failed", Alerts.spokenLine(listOf(a("1", 60)), now))
        assertEquals("2 alerts. The first: Backup failed The rest are on the Alerts screen.", Alerts.spokenLine(listOf(a("1", 60), a("2", 30, "Disk full")), now))
    }

    @Test fun aLongAlertIsSpokenByItsFirstLineAndShownWhole() {
        val steps = "Nutrition log is ready for your test (t234):\n1. Open the log\n2. Add a meal"
        assertEquals("Alert: Nutrition log is ready for your test (t234). The rest is on the Alerts screen.", Alerts.spokenLine(listOf(a("1", 60, steps)), now))
        assertEquals("2 alerts. The first: Nutrition log is ready for your test (t234): The rest are on the Alerts screen.",
            Alerts.spokenLine(listOf(a("1", 60, steps), a("2", 30)), now))
        assertEquals("Alert: $steps", Alerts.chatLine(a("1", 60, steps)))
        assertEquals("Alert: Backup failed? The rest is on the Alerts screen.", Alerts.spokenLine(listOf(a("1", 60, "Backup failed?\nlog")), now))
        assertEquals("Question from the server: Apply 2 fixes? one two Say Apply or Skip, or answer from the notification.",
            Alerts.spokenLine(listOf(a("1", 5, "Apply 2 fixes?\n- one\n- two", listOf("Apply", "Skip"))), now))
    }

    @Test fun aQuestionSaysItsAnswers() {
        assertEquals("Question from the server: Apply 2 fixes? Say Apply or Skip, or answer from the notification.",
            Alerts.spokenLine(listOf(a("1", 5, "Apply 2 fixes?", listOf("Apply", "Skip"))), now))
        assertEquals("Yes, No or Later", Alerts.choices(listOf("Yes", "No", "Later")))
    }

    @Test fun speechDropsMarkdownAndCapsLength() {
        assertEquals("Backup failed on Corsair", Alerts.forSpeech("**Backup** failed on `Corsair`"))
        assertEquals("one two", Alerts.forSpeech("- one\n- two"))
        val long = Alerts.forSpeech("word ".repeat(200))
        assertTrue(long.endsWith("The rest is on the Alerts screen.") && long.length < Alerts.SPOKEN_MAX + 40)
    }

    @Test fun unreachableOnlyWhenThePhoneIsOnline() {
        val t = 10_000_000L
        assertTrue(Alerts.unreachable(t - Alerts.UNREACHABLE_MS, t, phoneOnline = true))
        assertFalse(Alerts.unreachable(t - Alerts.UNREACHABLE_MS, t, phoneOnline = false))
        assertFalse(Alerts.unreachable(t - 60_000L, t, phoneOnline = true))
    }

    @Test fun summaryReadsTheLastTwelveHours() {
        val kept = listOf(a("1", 60), a("2", 120, "Disk full"), a("x", 13 * 3600))
        assertEquals("2 alerts in the last 12 hours. At T, Backup failed. At T, Disk full.", Alerts.summary(kept, now) { "T" })
        assertEquals("No alerts in the last 12 hours.", Alerts.summary(emptyList(), now) { "T" })
        assertEquals("At T, Backup failed.", Alerts.summary(kept, now, latestOnly = true) { "T" })
    }

    @Test fun askPhrases() {
        for (s in listOf("what are my alerts", "Read my alerts.", "any new alerts", "do I have any alerts")) assertTrue(s, Alerts.isAskCommand(s))
        for (s in listOf("set an alert for 5", "what are alerts", "turn off alerts")) assertFalse(s, Alerts.isAskCommand(s))
        for (s in listOf("Can you tell me about my alerts?", "please read me my alerts", "tell me my alerts")) assertTrue(s, Alerts.isAskCommand(s))
        for (s in listOf("Can you read me my most recent alert?", "what was my last alert", "read my latest alert")) {
            assertTrue(s, Alerts.isAskCommand(s)); assertTrue(s, Alerts.isLatestAsk(s))
        }
        assertFalse(Alerts.isLatestAsk("read my alerts"))
        assertFalse(Alerts.isAskCommand("can you set an alert for my last meeting"))
    }

    @Test fun serverJsonRoundTrips() {
        val o = JSONObject("""{"id":"q-ab","qid":"ab","ts":5,"text":"Apply?","source":"x","options":["Apply","Skip"]}""")
        val al = Alert.fromJson(o)!!
        assertTrue(al.open)
        assertEquals(al, Alert.listFromJson(Alert.listToJson(listOf(al))).single())
        assertNull(Alert.fromJson(JSONObject("""{"id":"x","text":" "}""")))
        assertEquals(emptyList<Alert>(), Alert.listFromJson("broken"))
    }

    // -- v67: answering by voice --

    @Test fun onlyOneOpenQuestionJustReadCanBeAnsweredByVoice() {
        val now = 10_000L
        val q = Alert("q-1", now - 5, "Apply 2 fixes?", qid = "1", options = listOf("Apply", "Skip"))
        assertEquals(q, Alerts.askedQuestion(listOf(q), now))
        assertNull(Alerts.askedQuestion(listOf(q, q.copy(id = "q-2", qid = "2")), now))
        assertNull(Alerts.askedQuestion(listOf(q.copy(answered = "Apply")), now))
        assertNull(Alerts.askedQuestion(listOf(Alert("a", now - 5, "Backup failed")), now))
    }

    @Test fun theWholeAnswerMustNameAnOption() {
        val o = listOf("Apply", "Skip")
        assertEquals(0, Alerts.answerIndex("apply", o))
        assertEquals(1, Alerts.answerIndex("Skip.", o))
        assertEquals(1, Alerts.answerIndex("answer skip please", o))
        assertEquals(0, Alerts.answerIndex("the first one", o))
        assertEquals(1, Alerts.answerIndex("second", o))
        for (no in listOf("skip it for now and tell me about the weather", "apply them later", "yes", "", "third", "what was the question")) {
            assertNull(no, Alerts.answerIndex(no, o))
        }
        assertEquals(0, Alerts.answerIndex("run it", listOf("Run it", "Hold")))
    }

    @Test fun `every alert has a chat line and a typed answer finds the one open question`() {
        val q = Alert("q-1", now - 5, "Apply 2 fixes?", qid = "1", options = listOf("Apply", "Skip"))
        assertEquals("Question from the server: Apply 2 fixes? (Apply or Skip)", Alerts.chatLine(q))
        assertEquals("Alert: Backup failed", Alerts.chatLine(Alert("a", now - 5, "Backup failed ")))
        assertEquals("Alert: Apply 2 fixes?", Alerts.chatLine(q.copy(answered = "Apply")))
        assertEquals(q, Alerts.typedQuestion(listOf(q, Alert("a", now - 5, "Backup failed")), now))
        assertNull(Alerts.typedQuestion(listOf(q.copy(ts = now - 3600)), now))
        assertNull(Alerts.typedQuestion(listOf(q, q.copy(id = "q-2", qid = "2")), now))
        assertEquals("Reply to the alert \"Backup failed\": fix it", Alerts.replyText("**Backup** failed", " fix it "))
    }
}
