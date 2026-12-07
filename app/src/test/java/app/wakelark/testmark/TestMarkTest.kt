package app.wakelark.testmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestMarkTest {
    private val start = "v53: 17 steps. Step 1 of 17: Say \"what's the weather\". Expect a short forecast."

    @Test fun aCardStartShowsStepOne() {
        val ui = CardTracker().onReply(start) as MarkUi.Show
        assertEquals("v53", ui.title); assertEquals(1, ui.n); assertEquals(17, ui.of)
        assertTrue(ui.text.startsWith("Say \"what's the weather\""))
    }

    @Test fun aCardWithNeedsStillParses() {
        val ui = CardTracker().onReply("v54 round 2: 12 steps. It lists 3 things you need; ask what you need first. Step 1 of 12: Do X. Expect Y.") as MarkUi.Show
        assertEquals("v54 round 2", ui.title); assertEquals(12, ui.of)
    }

    @Test fun markedMovesToTheNextStepOnlyWhileACardRuns() {
        val t = CardTracker()
        assertNull(t.onReply("Marked pass. Step 2 of 17: Do it."))
        t.onReply(start)
        val ui = t.onReply("Marked fail. Step 2 of 17: Say hi. Expect hello.") as MarkUi.Show
        assertEquals(2, ui.n); assertEquals("v53", ui.title)
        assertEquals(3, (t.onReply("Step 3 of 17: Next thing.") as MarkUi.Show).n)
    }

    @Test fun aRecipeGuideIsNotACard() {
        val t = CardTracker()
        assertNull(t.onReply("Sourdough bread: 9 steps. Step 1 of 9: Mix the flour."))
        assertNull(t.onReply("Step 2 of 9: Rest."))
        assertNull(t.active)
    }

    @Test fun doneAndStoppedEndTheCard() {
        val t = CardTracker()
        t.onReply(start)
        val d = t.onReply("v53 done: 15 pass, 1 fail, 1 skip.") as MarkUi.Done
        assertEquals("15 pass, 1 fail, 1 skip.", d.summary); assertNull(t.active)
        t.onReply(start)
        assertEquals(MarkUi.Clear, t.onReply("Stopped v53 at step 4 of 17."))
        assertNull(t.active)
    }

    @Test fun ordinaryRepliesAreIgnored() {
        val t = CardTracker()
        t.onReply(start)
        assertNull(t.onReply("It is 3 pm."))
        assertEquals("v53", t.active)
    }

    @Test fun theMarkIsTheSpokenTurn() {
        val r = TestMarkRequest.request("http://h:1/", "tok", TestMarkRequest.Result.FAIL, "v54")
        assertEquals("http://h:1/v1/responses", r.url.toString())
        assertEquals("Bearer tok", r.header("Authorization"))
        val b = org.json.JSONObject(TestMarkRequest.body(TestMarkRequest.Result.SKIP))
        assertEquals("skip", b.getString("input")); assertTrue(b.getBoolean("stream"))
    }

    @Test fun replyTextJoinsTheDeltas() {
        val sse = "event: response.created\ndata: {\"x\":1}\n\nevent: response.output_text.delta\ndata: {\"delta\":\"Marked pass. \"}\n\n" +
            "event: response.output_text.delta\ndata: {\"delta\":\"Step 2 of 3: Do it.\"}\n\ndata: [DONE]\n"
        assertEquals("Marked pass. Step 2 of 3: Do it.", TestMarkRequest.replyText(sse))
        assertEquals("", TestMarkRequest.replyText("garbage"))
    }

    @Test fun tapsMapToWords() {
        assertEquals(TestMarkRequest.Result.PASS, TestMarkRequest.Result.of("pass"))
        assertNull(TestMarkRequest.Result.of("nope")); assertNull(TestMarkRequest.Result.of(null))
    }
}
