package app.wakelark.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test

/** The phone's own 24 h of messages for "When I ask" (2026-10-29). */
class RecentMessagesTest {
    private val hour = 60 * 60_000L
    private val now = 1_761_700_000_000L

    private fun msg(i: Int, sender: String = "Sam", at: Long = now - (20 - i) * 60_000L) =
        RecentMessages.of(TextReplyFlow.IncomingText("pkg|k$i", "Messages", sender, "text $i", sentAt = at), at)

    @Test
    fun prunedToTheWindowOnWriteAndRead() {
        val old = RecentMessages.of(TextReplyFlow.IncomingText("pkg|old", "Messages", "Alex", "old one"), now - 25 * hour)
        val edge = RecentMessages.of(TextReplyFlow.IncomingText("pkg|edge", "Messages", "Alex", "edge"), now - 24 * hour)
        val broken = old.copy(id = "far", receivedAt = now + 3 * 24 * hour)
        val list = RecentMessages.add(listOf(old, edge, broken), msg(1), now)
        assertEquals(listOf("edge", "text 1"), list.map { it.text })
        assertEquals(listOf("text 1"), RecentMessages.select(list, now + hour).map { it.text })
    }

    @Test
    fun keepsAtMostMaxKeptAndReplacesARepeat() {
        var list = emptyList<RecentMessages.Kept>()
        repeat(RecentMessages.MAX_KEPT + 5) { list = RecentMessages.add(list, msg(it).copy(receivedAt = now), now) }
        assertEquals(RecentMessages.MAX_KEPT, list.size)
        assertEquals("text 5", list.first().text)
        val again = RecentMessages.add(list, list.last(), now)
        assertEquals(RecentMessages.MAX_KEPT, again.size)
    }

    @Test
    fun selectIsNewestFirstCappedAndNarrowsToANamedSender() {
        var list = emptyList<RecentMessages.Kept>()
        for (i in 0 until 14) list = RecentMessages.add(list, msg(i, sender = if (i % 2 == 0) "Sam" else "Alex"), now)
        val all = RecentMessages.select(list, now)
        assertEquals(RecentMessages.MAX_ATTACHED, all.size)
        assertEquals("text 13", all.first().text)
        assertEquals("text 4", all.last().text)
        val sam = RecentMessages.select(list, now, "sam")
        assertEquals(7, sam.size)
        assertTrue(sam.all { it.sender == "Sam" })
        // Nobody by that name in the window: all of them, so the assistant can say so.
        assertEquals(all, RecentMessages.select(list, now, "Jordan"))
    }

    @Test
    fun outcomesJoinTheirMessageOnceInOrder() {
        val m = msg(1)
        var list = RecentMessages.add(emptyList(), m, now)
        list = RecentMessages.withOutcome(list, m.id, "announced")
        list = RecentMessages.withOutcome(list, m.id, "read")
        list = RecentMessages.withOutcome(list, m.id, "announced")
        list = RecentMessages.withOutcome(list, "other", "skipped")
        assertEquals(listOf("announced", "read"), list.single().outcomes)
    }

    @Test
    fun survivesARoundTripAndADamagedStore() {
        val list = listOf(msg(1), msg(2, sender = "Alex").copy(group = "Family", outcomes = listOf("read")))
        assertEquals(list, RecentMessages.fromJson(RecentMessages.toJson(list)))
        assertEquals(emptyList<RecentMessages.Kept>(), RecentMessages.fromJson("{not json"))
        assertEquals(emptyList<RecentMessages.Kept>(), RecentMessages.fromJson(null))
        assertEquals(1, RecentMessages.fromJson("""[{"id":"a","text":"hi"},{"id":"","text":"x"},7,{"id":"b"}]""").size)
    }

    @Test
    fun wireCarriesWhatTheBridgeReads() {
        val w = RecentMessages.wire(msg(3).copy(outcomes = listOf("announced")))
        assertEquals(setOf("sender", "app", "group", "text", "sent_at", "received_at", "status"), w.keys().asSequence().toSet())
        assertEquals("text 3", w.getString("text"))
        assertEquals(JSONObject.NULL, w.get("group"))
        assertEquals("announced", w.getJSONArray("status").getString(0))
    }

    @Test
    fun textIsCappedLikeTheAlwaysUpload() {
        val k = RecentMessages.of(TextReplyFlow.IncomingText("pkg|k", "Messages", "Sam", "x".repeat(5000)), now)
        assertEquals(InboxReport.MAX_TEXT, k.text.length)
    }
}
