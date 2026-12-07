package app.wakelark.commands

import app.wakelark.calls.CallFlow
import app.wakelark.commands.PhoneData.Group
import app.wakelark.texts.RecentMessages
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.Base64

class PhoneDataTest {
    private fun decode(h: String) = JSONObject(String(Base64.getUrlDecoder().decode(h), Charsets.UTF_8))

    @Test fun parsesGetDirectives() {
        assertEquals(PhoneData.Request(Group.CONTACTS, "sam"), PhoneData.parse("get contacts sam"))
        assertEquals(PhoneData.Request(Group.CONTACTS, "sam lee"), PhoneData.parse("Get Contacts  sam lee "))
        assertEquals(PhoneData.Request(Group.MESSAGES, "from sam"), PhoneData.parse("get messages from sam"))
        assertEquals(PhoneData.Request(Group.MESSAGES, ""), PhoneData.parse("get messages"))
        assertNull(PhoneData.parse("get the contacts"))
        assertNull(PhoneData.parse("call sam"))
        assertNull(PhoneData.parse("get contactsx"))
    }

    @Test fun headerIsUrlSafeBase64OfTheContractJson() {
        val h = PhoneData.header(Group.CONTACTS, "sam", listOf("Sam Lee, mobile 713 555 0123"))
        assertTrue(h.none { it == '+' || it == '/' || it.code > 127 })
        val j = decode(h)
        assertEquals("contacts", j.getString("group"))
        assertEquals("sam", j.getString("query"))
        assertEquals("Sam Lee, mobile 713 555 0123", j.getJSONArray("rows").getString(0))
    }

    @Test fun capsRowsAndRowLength() {
        val j = decode(PhoneData.header(Group.MESSAGES, "", List(14) { "x".repeat(300) }))
        assertEquals(10, j.getJSONArray("rows").length())
        assertEquals(160, j.getJSONArray("rows").getString(0).length)
        assertEquals(0, decode(PhoneData.header(Group.MESSAGES, "zzz", emptyList())).getJSONArray("rows").length())
    }

    @Test fun nonAsciiSurvivesTheHeader() {
        assertEquals("Zoë Ångström", decode(PhoneData.header(Group.CONTACTS, "zoe", listOf("Zoë Ångström"))).getJSONArray("rows").getString(0))
    }

    @Test fun offLineAndChatLines() {
        assertEquals("Contacts aren't shared with the assistant. You can turn that on in Settings, Privacy.", PhoneData.offLine(Group.CONTACTS))
        assertEquals("Messages aren't shared with the assistant. You can turn that on in Settings, Privacy.", PhoneData.offLine(Group.MESSAGES))
        assertEquals("Shared 3 contacts with the assistant.", PhoneData.chatLine(Group.CONTACTS, 3))
        assertEquals("Shared 1 message with the assistant.", PhoneData.chatLine(Group.MESSAGES, 1))
        assertEquals("Shared no contacts with the assistant.", PhoneData.chatLine(Group.CONTACTS, 0))
        assertEquals("Phone data sent: contacts rows=3", PhoneData.sentLog(Group.CONTACTS, 3))
        assertEquals("Phone data not shared: messages", PhoneData.offLog(Group.MESSAGES))
    }

    @Test fun oneHopDropsOnlyGets() {
        assertEquals(listOf("set a timer for 5 minutes") to 2,
            PhoneData.afterOneHop(listOf("get contacts sam", "set a timer for 5 minutes", "get messages")))
        assertEquals(emptyList<String>() to 0, PhoneData.afterOneHop(emptyList()))
    }

    private fun c(id: Long, name: String, number: String, k: CallFlow.Kind = CallFlow.Kind.MOBILE) = CallFlow.Candidate(id, name, number, k)

    @Test fun contactsMatchAFirstNameAndListEveryNumber() {
        val all = listOf(c(1, "Sam Lee", "713 555 0123"), c(1, "Sam Lee", "713 555 0111", CallFlow.Kind.HOME),
            c(2, "Natalie Cruz", "713 555 0133"), c(3, "Alex Doe", "713 555 0188", CallFlow.Kind.OTHER))
        assertEquals(listOf("Sam Lee, mobile 713 555 0123, home 713 555 0111"), PhoneData.contactRows("sam", all))
        assertEquals(listOf("Natalie Cruz, mobile 713 555 0133"), PhoneData.contactRows("nataly", all))
        assertEquals(listOf("Alex Doe, other 713 555 0188"), PhoneData.contactRows("alex", all))
        assertTrue(PhoneData.contactRows("zed", all).isEmpty())
        assertTrue(PhoneData.contactRows("", all).isEmpty())
    }

    @Test fun contactsListNearMatchesAfterTheExactOne() {
        val all = listOf(c(4, "Samantha Ray", "713 555 0144"), c(1, "Sam Lee", "713 555 0123"))
        assertEquals(listOf("Sam Lee, mobile 713 555 0123", "Samantha Ray, mobile 713 555 0144"), PhoneData.contactRows("sam", all))
        // A call still picks the exact name alone.
        assertEquals(listOf(1L), CallFlow.match("sam", all).map { it.contactId })
    }

    @Test fun contactsCappedAtTen() {
        val all = (1L..15).map { c(it, "Sam $it", "555 000 00$it") }
        assertEquals(10, PhoneData.contactRows("sam", all).size)
    }

    private fun m(sender: String, text: String, at: Long) = RecentMessages.Kept("$sender$at", sender, "WhatsApp", null, text, at, at)

    @Test fun messageFindByWordsAndRowShape() {
        val now = 10_000_000L
        val list = listOf(m("Sam", "see you at 5", now - 2000), m("Alex", "pizza tonight?", now - 1000))
        val bySender = RecentMessages.find(list, now, "from sam") { w -> if ("sam" in w) "Sam" else null }
        assertEquals(listOf("Sam"), bySender.map { it.sender })
        assertEquals(listOf("Alex"), RecentMessages.find(list, now, "pizza") { null }.map { it.sender })
        assertEquals(listOf("Alex", "Sam"), RecentMessages.find(list, now, "", { null }).map { it.sender })
        assertEquals(listOf("Alex", "Sam"), RecentMessages.find(list, now, "latest messages", { null }).map { it.sender })
        val row = PhoneData.messageRows(bySender, ZoneId.of("UTC")).single()
        assertEquals("Sam (WhatsApp, 02:46): see you at 5", row)
    }
}
