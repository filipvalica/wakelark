package app.wakelark.texts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnMessageTest {
    @Test
    fun blankOrMissingSenderIsKept() {
        assertFalse(OwnMessage.isEcho(null, null, "Pat", null))
        assertFalse(OwnMessage.isEcho("", null, "Pat", null))
        assertFalse(OwnMessage.isEcho("   ", null, "Pat", "k1"))
    }

    @Test
    fun exactOwnerMatchIsAnEcho() {
        assertTrue(OwnMessage.isEcho("Pat", null, "Pat", null))
        assertTrue(OwnMessage.isEcho("You", null, null, null))
        assertTrue(OwnMessage.isEcho("me", null, "Pat", null))
        assertTrue(OwnMessage.isEcho("Someone", "k1", "Pat", "k1"))
    }

    @Test
    fun otherSendersAreKept() {
        assertFalse(OwnMessage.isEcho("Sam", null, "Pat", null))
        assertFalse(OwnMessage.isEcho("Pat Lee", null, "Pat", null))
        assertFalse(OwnMessage.isEcho("Sam", "k2", "Pat", "k1"))
        assertFalse(OwnMessage.isEcho("Youssef", null, "Pat", null))
    }
}
