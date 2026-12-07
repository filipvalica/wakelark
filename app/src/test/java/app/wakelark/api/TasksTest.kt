package app.wakelark.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasksTest {
    private val body = """{"enabled":true,"source":"test","tasks":[
        {"id":"a","title":"Return books","status":"open","due":"2026-11-20","priority":"low","waiting_on_you":false,"decision":null,"updated":"2026-11-02T09:00:00"},
        {"id":"b","title":"Choose tile","status":"open","due":"2026-12-01","priority":"low","waiting_on_you":true,"decision":"Matte or gloss","updated":"2026-11-05T09:00:00"},
        {"id":"c","title":"Chimney","status":"open","due":null,"priority":"high","waiting_on_you":false,"decision":null,"updated":"2026-11-19T09:00:00"},
        {"id":"","title":"no id"}]}"""

    @Test fun parsesTheServerAnswerAndDropsRowsWithoutAnId() {
        val l = Tasks.parse(body)!!
        assertTrue(l.enabled); assertEquals("test", l.source); assertEquals(listOf("a", "b", "c"), l.tasks.map { it.id })
        assertNull(l.tasks[0].decision); assertNull(l.tasks[2].due); assertTrue(l.tasks[1].waitingOnYou)
        assertEquals("Matte or gloss", l.tasks[1].decision)
    }

    @Test fun disabledAndErrorAnswers() {
        val off = Tasks.parse("""{"enabled":false,"source":null,"tasks":[]}""")!!
        assertFalse(off.enabled); assertNull(off.source)
        assertEquals("boom", Tasks.parse("""{"enabled":true,"source":"command","tasks":[],"error":"boom"}""")!!.error)
        assertNull(Tasks.parse("not json"))
    }

    @Test fun eachSortPutsADifferentTaskFirst() {
        val t = Tasks.parse(body)!!.tasks
        fun first(by: String) = Tasks.sorted(t, by).first().id
        assertEquals("a", first("due")); assertEquals("c", first("priority"))
        assertEquals("b", first("waiting")); assertEquals("c", first("updated"))
        assertEquals(listOf("a", "b", "c"), Tasks.sorted(t, "due").map { it.id })
        assertEquals(listOf("c", "a", "b"), Tasks.sorted(t, "priority").map { it.id })
    }

    @Test fun writeRequestsCarryTheIdAsOnePathSegmentAndTheNote() {
        val r = Tasks.writeRequest("http://h:1/", "tok", "a/../b", "note", "go expedited")
        assertEquals("POST", r.method); assertEquals("http://h:1/v1/tasks/a%2F..%2Fb/note", r.url.toString())
        assertEquals("Bearer tok", r.header("Authorization"))
        val d = Tasks.writeRequest("http://h:1", "", "a", "done")
        assertEquals("http://h:1/v1/tasks/a/done", d.url.toString()); assertNull(d.header("Authorization"))
        assertEquals("http://h:1/v1/tasks", Tasks.listRequest("http://h:1/", "").url.toString())
    }

    @Test fun aRefusalKeepsTheSourcesWords() {
        assertNull(Tasks.parseWrite("""{"ok":true,"error":null}"""))
        assertEquals("locked by an agent", Tasks.parseWrite("""{"ok":false,"error":"locked by an agent"}"""))
        assertEquals("refused", Tasks.parseWrite("""{"ok":false}"""))
        assertEquals("unreadable answer from the server", Tasks.parseWrite("nope"))
    }
}
