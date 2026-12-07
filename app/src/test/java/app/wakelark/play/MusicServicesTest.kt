package app.wakelark.play

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MusicServicesTest {
    private val manifest: String by lazy {
        listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.exists() }.readText()
    }

    @Test
    fun everyServicePackageIsNamedInTheManifestQueries() {
        // Android 11+ hides apps that are not named: a row without its package would never be found.
        for (s in MusicServices.ALL) assertTrue("${s.name}: ${s.pkg}", manifest.contains("<package android:name=\"${s.pkg}\" />"))
        assertTrue(manifest.contains("android.media.action.MEDIA_PLAY_FROM_SEARCH"))
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"))
        assertTrue(!manifest.contains("QUERY_ALL_PACKAGES"))
    }

    @Test
    fun aliasesAreLowercaseUniqueAndPackagesToo() {
        val aliases = MusicServices.ALL.flatMap { it.aliases }
        assertEquals(aliases.size, aliases.toSet().size)
        for (a in aliases) assertEquals(a, MusicServices.norm(a))
        assertEquals(MusicServices.ALL.size, MusicServices.ALL.map { it.pkg }.toSet().size)
    }

    @Test
    fun theNamedServicesAreThere() {
        val names = MusicServices.ALL.map { it.name }.toSet()
        for (n in listOf("YouTube Music", "Spotify", "Amazon Music", "Apple Music", "Pandora", "Deezer", "Tidal", "SoundCloud", "YouTube", "Pocket Casts", "Audible", "Libby"))
            assertTrue(n, n in names)
        assertEquals("YouTube Music", MusicServices.byPhrase("Google Music")?.name)
        assertEquals("YouTube Music", MusicServices.byPhrase("google podcasts")?.name)
        assertEquals("YouTube Music", MusicServices.byPhrase("the YouTube Music app")?.name)
        assertEquals("YouTube", MusicServices.byPhrase("youtube")?.name)
        assertNull(MusicServices.byPhrase("music"))
        assertEquals(false, MusicServices.byPhrase("audible")!!.searchable)
    }
}
