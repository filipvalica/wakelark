package app.wakelark.api

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProfilesTest {
    @After fun reset() = Profiles.clear("test")

    @Test fun parsesTheServerList() {
        val l = Profiles.parse("""[{"name":"mycoach","description":"Mentor","model":"sonnet"},{"name":" ","description":"x"},{"name":"mydoc"}]""")!!
        assertEquals(listOf(Profiles.Profile("mycoach", "Mentor", "sonnet"), Profiles.Profile("mydoc", "", "")), l)
        assertEquals(emptyList<Profiles.Profile>(), Profiles.parse("[]"))
        assertNull(Profiles.parse("""{"error":"x"}"""))
        assertNull(Profiles.parse("not json"))
    }

    @Test fun requestIsAGetWithTheToken() {
        val r = Profiles.request("http://h:1/", "tok")
        assertEquals("GET", r.method); assertEquals("http://h:1/v1/profiles", r.url.toString()); assertEquals("Bearer tok", r.header("Authorization"))
        assertNull(Profiles.request("http://h:1", "").header("Authorization"))
    }

    @Test fun serverEndsTheProfileWithAnEmptyKey() {
        assertTrue(Profiles.endedBy("""{"type":"response.completed","response":{"id":"r","metadata":{"profile":""}}}"""))
        assertTrue(Profiles.endedBy("""{"id":"r","metadata":{"profile":null}}"""))
        assertFalse(Profiles.endedBy("""{"id":"r","metadata":{"profile":"mycoach"}}"""))
        assertFalse(Profiles.endedBy("""{"id":"r","metadata":{}}"""))
        assertFalse(Profiles.endedBy("""{"id":"r"}"""))
        assertFalse(Profiles.endedBy("oops"))
    }

    @Test fun selectAndClear() {
        Profiles.select(" mycoach "); assertEquals("mycoach", Profiles.active.value)
        Profiles.select(""); assertNull(Profiles.active.value)
        Profiles.select("x"); Profiles.clear("test"); assertNull(Profiles.active.value)
    }

    @Test fun theTurnCarriesTheActiveProfile() {
        val s = File("src/main/java/app/wakelark/api/AssistantApiClient.kt").readText()
        assertTrue(s.contains("""Profiles.active.value?.let { put("metadata", JSONObject().put("profile", it)) }"""))
        assertTrue(File("src/main/java/app/wakelark/settings/SettingsManager.kt").readText().contains("Profiles.clear(\"new session\")"))  // a new session; the server ends the rest
    }
}
