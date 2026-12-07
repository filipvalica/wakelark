package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GalleryCopyTest {
    @Test
    fun offNeverSaves() {
        var calls = 0
        assertNull(GalleryCopy.ifEnabled(false) { calls++; "uri" })
        assertEquals(0, calls)
    }

    @Test
    fun onSavesOnceAndPassesTheResultThrough() {
        var calls = 0
        assertEquals("uri", GalleryCopy.ifEnabled(true) { calls++; "uri" })
        assertEquals(1, calls)
        assertNull(GalleryCopy.ifEnabled<String>(true) { null })
    }

    @Test
    fun aTimeoutThenALateAnswerRunsOnce() {
        val got = mutableListOf<String?>()
        val once = OnceCallback<String> { got += it }
        assertEquals(true, once.complete(null))
        assertFalse(once.complete("late screenshot"))
        assertEquals(listOf<String?>(null), got)
    }

    @Test
    fun aPictureOnlySentToTheAssistantFollowsTheSetting() {
        org.junit.Assert.assertFalse(GalleryCopy.toGallery(sentToAssistant = true, enabled = false))
        org.junit.Assert.assertTrue(GalleryCopy.toGallery(sentToAssistant = true, enabled = true))
        // "Take a photo" sends nothing: always saved, whatever the setting.
        org.junit.Assert.assertTrue(GalleryCopy.toGallery(sentToAssistant = false, enabled = false))
        org.junit.Assert.assertTrue(GalleryCopy.toGallery(sentToAssistant = false, enabled = true))
    }

    @Test
    fun stillsOverTheCapDropTheOldestAndIgnoreOtherFiles() {
        val names = (1..5).map { "Wakelark_still_2026111${it}_100000_000.jpg" } + ".nomedia"
        assertEquals(listOf(names[0], names[1]), LookGallery.excess(names.reversed(), max = 3))
        assertEquals(emptyList<String>(), LookGallery.excess(names, max = 5))
    }
}
