package app.wakelark.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelTagTest {
    @Test fun `a part card carries the render and the viewer url`() {
        val t = "Here is the bracket.\n[[part: parts/bracket/render.png | http://100.64.0.1:3939/viewer]]\nSay approve to print."
        assertEquals(listOf(ModelTag.Card("parts/bracket/render.png", "http://100.64.0.1:3939/viewer")), ModelTag.cards(t))
        assertEquals("Here is the bracket.\n\nSay approve to print.", ModelTag.strip(t))
    }

    @Test fun `a part card without a viewer has no button and a bad url is dropped`() {
        assertEquals(listOf(ModelTag.Card("a.png", null)), ModelTag.cards("[[part: a.png]]"))
        assertEquals(listOf(ModelTag.Card("a.png", null)), ModelTag.cards("[[part: a.png | file:///etc/passwd]]"))
        assertEquals(emptyList<ModelTag.Card>(), ModelTag.cards("[[part:  | http://x/viewer]]"))
    }

    @Test fun `show model takes the url as sent and only http`() {
        assertEquals("http://100.64.0.1:3939/viewer", ModelTag.showUrl("show model http://100.64.0.1:3939/viewer"))
        assertEquals("https://h/Viewer?A=b", ModelTag.showUrl("Show the model https://h/Viewer?A=b"))
        assertNull(ModelTag.showUrl("show the model"))
        assertNull(ModelTag.showUrl("show model javascript:alert(1)"))
    }

    @Test fun `the server's image and model tags make a card and are stripped`() {
        val t = "A lever.\n[[image: part/lever.png]]\n[[model: part/lever.stl]]\nSay approve."
        assertEquals(listOf(ModelTag.Card("part/lever.png", "part/lever.stl")), ModelTag.cards(t))
        assertEquals("part/lever.stl", ModelTag.modelPath(t))
        assertEquals("A lever.\n\nSay approve.", ModelTag.strip(t))
        assertEquals(emptyList<ModelTag.Card>(), ModelTag.cards("[[model: part/lever.stl]]"))
    }
}
