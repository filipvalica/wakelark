package app.wakelark.state

import app.wakelark.play.AppEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneStateTest {
    private val apps = listOf(AppEntry("Spotify", "com.spotify.music"), AppEntry("Audible", "com.audible.application"), AppEntry("Maps", "com.example.maps"))
    private fun input(
        installed: List<AppEntry> = apps, allowed: Set<String> = setOf("com.audible.application"), music: String = "", time: String = "12h",
        units: String = "imperial", write: String = "confirm", off: List<String> = listOf("media", "timers"), delivery: String = "phone", version: String = "v49",
    ) = PhoneState.Input(version, installed, allowed, music, time, units, write, off, delivery)

    @Test
    fun documentIsValidJsonWithEveryField() {
        val doc = PhoneState.build(input(allowed = setOf("com.audible.application", "com.spotify.music", "com.example.maps"), music = "com.spotify.music"))
        val j = JSONObject(doc.body)
        assertEquals(PhoneState.SCHEMA, j.getInt("schema"))
        assertEquals("v49", j.getString("app_version"))
        assertEquals(doc.hash, j.getString("hash"))
        assertEquals(listOf("Audible", "Maps", "Spotify"), (0 until j.getJSONArray("apps").length()).map { j.getJSONArray("apps").getJSONObject(it).getString("label") })
        assertEquals("com.audible.application", j.getJSONArray("allowed_apps").getJSONObject(0).getString("pkg"))
        assertEquals("com.spotify.music", j.getString("music_app"))
        assertEquals("Spotify", j.getString("music_app_label"))
        assertEquals("12h", j.getJSONObject("prefs").getString("time"))
        assertEquals("imperial", j.getJSONObject("prefs").getString("units"))
        assertEquals("confirm", j.getString("write_mode"))
        assertEquals("phone", j.getString("reminder_delivery"))
        assertEquals(listOf("media", "timers"), (0 until j.getJSONArray("commands_off").length()).map { j.getJSONArray("commands_off").getString(it) })
    }

    @Test
    fun hashIsShortStableAndCoversEverySetting() {
        val base = PhoneState.build(input())
        assertEquals(PhoneState.HASH_CHARS, base.hash.length)
        assertTrue(base.hash.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(base, PhoneState.build(input()))
        assertEquals("order of the installed list does not matter", base.hash, PhoneState.build(input(installed = apps.reversed())).hash)
        assertEquals("order of the switched-off list does not matter", base.hash, PhoneState.build(input(off = listOf("timers", "media"))).hash)
        val changed = listOf(
            input(allowed = emptySet()), input(allowed = setOf("com.audible.application", "com.spotify.music")), input(music = "com.spotify.music"),
            input(time = "24h"), input(units = "metric"), input(write = "undo:5"), input(off = emptyList()), input(delivery = "server"), input(version = "v50"),
            input(installed = apps + AppEntry("Clock", "com.example.clock"), allowed = setOf("com.audible.application", "com.example.clock")), input(installed = apps.drop(1), allowed = setOf("com.audible.application", "com.example.maps")),
        )
        for (c in changed) assertNotEquals(base.hash, PhoneState.build(c).hash)
    }

    @Test
    fun hashIsOfTheDocumentWithoutItself() {
        val i = input()
        val doc = PhoneState.build(i)
        val canonical = PhoneState.canonical(i, apps.filter { it.pkg in i.allowedPkgs }.sortedBy { it.label.lowercase() })
        assertEquals(PhoneState.hash(canonical), doc.hash)
        assertEquals(canonical.dropLast(1) + ",\"hash\":\"${doc.hash}\"}", doc.body)
    }

    @Test
    fun onlyAppsTheAssistantMayOpenAreSent() {
        val j = JSONObject(PhoneState.build(input(allowed = setOf("com.audible.application"), music = "com.spotify.music")).body)
        assertEquals(1, j.getJSONArray("apps").length())
        assertEquals("Audible", j.getJSONArray("apps").getJSONObject(0).getString("label"))
        assertEquals("a music app outside the list still has its label", "Spotify", j.getString("music_app_label"))
        assertEquals(0, JSONObject(PhoneState.build(input(allowed = emptySet())).body).getJSONArray("apps").length())
    }

    @Test
    fun allowedListHoldsOnlyInstalledApps() {
        val j = JSONObject(PhoneState.build(input(allowed = setOf("com.audible.application", "gone.app"))).body)
        assertEquals(1, j.getJSONArray("allowed_apps").length())
    }

    @Test
    fun labelsAndPackagesAreBounded() {
        val long = AppEntry("x".repeat(200), "a.b")
        val badPkg = AppEntry("Odd", "p".repeat(PhoneState.MAX_PKG + 1))
        val j = JSONObject(PhoneState.build(input(installed = listOf(long, badPkg, AppEntry("Dup", "a.b")), allowed = setOf("a.b", badPkg.pkg))).body)
        val list = j.getJSONArray("apps")
        assertEquals(1, list.length())
        assertEquals(PhoneState.MAX_LABEL, list.getJSONObject(0).getString("label").length)
    }

    @Test
    fun awkwardCharactersSurviveAsJson() {
        val j = JSONObject(PhoneState.build(input(installed = listOf(AppEntry("A \"quoted\" \\ app\nnew [line]", "a.b")), allowed = setOf("a.b"))).body)
        assertEquals("A \"quoted\" \\ app\nnew [line]", j.getJSONArray("apps").getJSONObject(0).getString("label"))
    }

    @Test
    fun bodyStaysUnderTheServerLimitByDroppingTheLastApps() {
        val many = (1..2000).map { AppEntry("App number $it with a longish label", "com.example.app.number$it") }
        val doc = PhoneState.build(input(installed = many, allowed = many.map { it.pkg }.toSet()))
        assertTrue(doc.body.toByteArray().size <= PhoneState.MAX_BYTES)
        val n = JSONObject(doc.body).getJSONArray("apps").length()
        assertTrue(n in 100 until 2000)
        assertEquals(JSONObject(doc.body).getString("hash"), doc.hash)
        assertEquals(doc, PhoneState.build(input(installed = many.reversed(), allowed = many.map { it.pkg }.toSet())))
    }

    @Test
    fun automaticMusicAppIsSaidInWords() {
        assertEquals("Automatic", JSONObject(PhoneState.build(input(music = "")).body).getString("music_app_label"))
    }

    @Test
    fun policySendsAChangedHashOnceAndBacksOffAfterAFailure() {
        val p = StatePolicy(retryGapMs = 30_000, forceGapMs = 15_000)
        assertTrue(p.shouldSend("a", 0, forced = false))
        p.recordAttempt("a", 0, ok = true)
        assertFalse("same hash is not sent again", p.shouldSend("a", 100_000, forced = false))
        assertTrue(p.shouldSend("b", 100_000, forced = false))
        p.recordAttempt("b", 100_000, ok = false)
        assertFalse("a failed send waits", p.shouldSend("b", 110_000, forced = false))
        assertTrue(p.shouldSend("b", 130_000, forced = false))
    }

    @Test
    fun policyForcedResendIsRateLimitedSoAStaleServerCannotLoopTheApp() {
        val p = StatePolicy()
        assertTrue(p.shouldSend("a", 1_000, forced = true))
        p.recordAttempt("a", 1_000, ok = true)
        assertFalse(p.shouldSend("a", 5_000, forced = true))
        assertFalse(p.shouldSend("a", 15_999, forced = true))
        assertTrue(p.shouldSend("a", 16_000, forced = true))
    }

    @Test
    fun refreshDirectiveWords() {
        for (s in listOf("refresh phone state", "Refresh the phone state", "please refresh phone state", "resend phone state.", "update my phone info", "send app state"))
            assertTrue(s, StateDirective.isRefresh(s))
        for (s in listOf("refresh", "refresh the page", "open phone", "phone state of the art", "call Alex", "refresh phone state and open Spotify"))
            assertFalse(s, StateDirective.isRefresh(s))
    }

    @Test
    fun requestGoesToTheStateEndpointWithTheToken() {
        val r = PhoneStateRequest.request("http://100.64.0.2:8091/", "tok", "{}")
        assertEquals("http://100.64.0.2:8091/v1/state", r.url.toString())
        assertEquals("POST", r.method)
        assertEquals("Bearer tok", r.header("Authorization"))
        assertEquals(null, PhoneStateRequest.request("http://h", "", "{}").header("Authorization"))
    }

    @Test
    fun staleHeader() {
        assertTrue(PhoneStateRequest.isStale("stale"))
        assertTrue(PhoneStateRequest.isStale(" Stale "))
        assertFalse(PhoneStateRequest.isStale(null))
        assertFalse(PhoneStateRequest.isStale("ok"))
    }

    private fun st(key: String, value: String = "On", label: String = "Label $key", page: String = "Privacy & data") = PhoneState.Setting(key, label, page, value)
    private fun withSettings(list: List<PhoneState.Setting>) = PhoneState.build(input().plusSettings(list))
    private fun PhoneState.Input.plusSettings(settings: List<PhoneState.Setting>) =
        PhoneState.Input(appVersion, installed, allowedPkgs, musicApp, time, units, writeMode, commandsOff, reminderDelivery, settings)

    @Test
    fun settingsSectionHasKeyLabelPageAndValueInKeyOrder() {
        val j = JSONObject(withSettings(listOf(st("wake_clips", "On", "Save wake audio for tuning"), st("cue_mode", "Tones", "Cue style", "Sounds & voice"))).body)
        val a = j.getJSONArray("settings")
        assertEquals(2, a.length())
        assertEquals("cue_mode", a.getJSONObject(0).getString("key"))
        assertEquals("Cue style", a.getJSONObject(0).getString("label"))
        assertEquals("Sounds & voice", a.getJSONObject(0).getString("page"))
        assertEquals("Tones", a.getJSONObject(0).getString("value"))
        assertEquals("On", a.getJSONObject(1).getString("value"))
    }

    @Test
    fun noSettingsStillWritesAnEmptySection() {
        assertEquals(0, JSONObject(PhoneState.build(input()).body).getJSONArray("settings").length())
    }

    @Test
    fun secretsAndTheServerAddressAreNeverSent() {
        val body = withSettings(listOf(st("api_token", "sk-123"), st("server_url", "http://100.64.0.2"), st("server_address", "x"), st("db_password", "p"),
            st("client_secret", "s"), st("gateway_token", "g"), st("wake_clips"))).body
        val a = JSONObject(body).getJSONArray("settings")
        assertEquals(listOf("wake_clips"), (0 until a.length()).map { a.getJSONObject(it).getString("key") })
        for (leak in listOf("sk-123", "100.64.0.2", "client_secret")) assertFalse(leak, body.contains(leak))
        assertTrue(PhoneState.isSecretKey("API_TOKEN"))
        assertFalse(PhoneState.isSecretKey("wake_clips"))
    }

    @Test
    fun settingValuesAreCappedOneLineAndDeduplicated() {
        val long = "w".repeat(300)
        val a = JSONObject(withSettings(listOf(st("word_fixes", "a\n  b\t$long"), st("word_fixes", "again"), st("", "blank key"))).body).getJSONArray("settings")
        assertEquals(1, a.length())
        val v = a.getJSONObject(0).getString("value")
        assertEquals(PhoneState.MAX_SETTING_VALUE, v.length)
        assertTrue(v.startsWith("a b w"))
    }

    @Test
    fun anyChangedSettingChangesTheHash() {
        val base = withSettings(listOf(st("wake_clips", "On"), st("cue_mode", "Tones")))
        assertEquals(base.hash, withSettings(listOf(st("cue_mode", "Tones"), st("wake_clips", "On"))).hash)
        assertNotEquals(base.hash, withSettings(listOf(st("wake_clips", "Off"), st("cue_mode", "Tones"))).hash)
        assertNotEquals(base.hash, withSettings(listOf(st("wake_clips", "On"))).hash)
        assertNotEquals(base.hash, withSettings(listOf(st("wake_clips", "On"), st("cue_mode", "Tones"), st("units", "Metric"))).hash)
    }

    @Test
    fun settingsAreKeptWhenTheAppListMustBeCut() {
        val many = (1..2000).map { AppEntry("App number $it with a longish label", "com.example.app.number$it") }
        val settings = (1..120).map { st("setting_%03d".format(it), "value $it") }
        val doc = PhoneState.build(input(installed = many, allowed = many.map { it.pkg }.toSet()).plusSettings(settings))
        assertTrue(doc.body.toByteArray().size <= PhoneState.MAX_BYTES)
        assertEquals(120, JSONObject(doc.body).getJSONArray("settings").length())
        assertTrue(JSONObject(doc.body).getJSONArray("apps").length() < 2000)
    }

    @Test
    fun aFullSettingsSectionFitsTheCapWithRoomForApps() {
        val settings = (1..PhoneState.MAX_SETTINGS + 40).map { st("setting_%03d".format(it), "v".repeat(PhoneState.MAX_SETTING_VALUE), "L".repeat(80), "P".repeat(60)) }
        val doc = PhoneState.build(input().plusSettings(settings))
        assertEquals(PhoneState.MAX_SETTINGS, JSONObject(doc.body).getJSONArray("settings").length())
        assertTrue("worst case settings alone are ${doc.body.length} bytes", doc.body.toByteArray().size < PhoneState.MAX_BYTES)
        val real = (1..80).map { st("setting_%03d".format(it), "value $it", "A typical setting label $it", "Sounds & voice") }
        assertTrue("a real list is ${PhoneState.build(input().plusSettings(real)).body.length} bytes", PhoneState.build(input().plusSettings(real)).body.length < 20_000)
    }

    @Test
    fun permissionsAndRecentActionsRideInTheDocumentAndChangeTheHash() {
        val base = PhoneState.build(input())
        val withPerms = PhoneState.build(input().copy(permissions = mapOf("screen_reading" to true, "camera" to false)))
        val j = JSONObject(withPerms.body)
        assertTrue(j.getJSONObject("permissions").getBoolean("screen_reading"))
        assertFalse(j.getJSONObject("permissions").getBoolean("camera"))
        assertEquals(0, JSONObject(base.body).getJSONObject("permissions").length())
        assertNotEquals(base.hash, withPerms.hash)
        val a = PhoneState.Action("2026-11-18 15:42:00", "user", "screenshot", "what's on my screen", true)
        val withActions = PhoneState.build(input().copy(recentActions = listOf(a)))
        val row = JSONObject(withActions.body).getJSONArray("recent_actions").getJSONObject(0)
        assertEquals("user", row.getString("by"))
        assertEquals("screenshot", row.getString("what"))
        assertTrue(row.getBoolean("ok"))
        assertNotEquals(base.hash, withActions.hash)
        assertTrue("no outcome yet reads as null", JSONObject(PhoneState.build(input().copy(recentActions = listOf(a.copy(ok = null)))).body)
            .getJSONArray("recent_actions").getJSONObject(0).isNull("ok"))
    }

    private fun json(i: PhoneState.Input) = JSONObject(PhoneState.build(i).body)

    @Test
    fun shareBlockIsAlwaysThereAndAlarmsTimersFollowTheirToggle() {
        val alarms = listOf(PhoneState.Alarm("06:30", "2026-11-29", "", "gym"))
        val timers = listOf(PhoneState.Timer("pasta", 1_800_000_000L))
        val on = json(input().copy(alarms = alarms, timers = timers, share = PhoneState.Share(messages = "ask")))
        val share = on.getJSONObject("share")
        assertTrue(share.getBoolean("actions")); assertTrue(share.getBoolean("alarms")); assertTrue(share.getBoolean("settings"))
        assertFalse(share.getBoolean("contacts")); assertEquals("ask", share.getString("messages"))
        val a = on.getJSONArray("alarms").getJSONObject(0)
        assertEquals("06:30", a.getString("time")); assertEquals("2026-11-29", a.getString("date")); assertEquals("", a.getString("repeat"))
        assertEquals("gym", a.getString("label")); assertTrue(a.getBoolean("on"))
        assertEquals(1_800_000_000L, on.getJSONArray("timers").getJSONObject(0).getLong("ends"))
        assertEquals("pasta", on.getJSONArray("timers").getJSONObject(0).getString("name"))

        val off = json(input().copy(alarms = alarms, timers = timers, share = PhoneState.Share(alarms = false)))
        assertFalse(off.has("alarms")); assertFalse(off.has("timers")); assertFalse(off.getJSONObject("share").getBoolean("alarms"))
        assertNotEquals(PhoneState.build(input().copy(alarms = alarms, timers = timers)).hash, PhoneState.build(input().copy(alarms = alarms, timers = timers, share = PhoneState.Share(alarms = false))).hash)
    }

    @Test
    fun aTimerChangeChangesTheHash() {
        val a = PhoneState.build(input().copy(timers = listOf(PhoneState.Timer("pasta", 100))))
        assertNotEquals(a.hash, PhoneState.build(input().copy(timers = listOf(PhoneState.Timer("pasta", 160)))).hash)
        assertNotEquals(a.hash, PhoneState.build(input()).hash)
    }

    @Test
    fun timersAreEndTimesInSecondsAndAlarmsAreLocalClockTimes() {
        val zone = java.time.ZoneId.of("America/Chicago")
        val at = java.time.ZonedDateTime.of(2026, 11, 29, 6, 30, 0, 0, zone).toInstant().toEpochMilli()
        val (alarms, timers) = PhoneState.alarmsAndTimers(listOf(
            app.wakelark.timers.TimerManager.Timer(1, "gym", at, 1000, alarm = true),
            app.wakelark.timers.TimerManager.Timer(2, "pasta", 1_800_000_123_456L, 1000),
            app.wakelark.timers.TimerManager.Timer(3, null, 1_800_000_200_000L, 1000),
            app.wakelark.timers.TimerManager.Timer(4, "flip the steaks", 1_800_000_300_000L, 1000, remind = true),
        ), zone)
        assertEquals(listOf(PhoneState.Alarm("06:30", "2026-11-29", "", "gym")), alarms)
        assertEquals(listOf(PhoneState.Timer("pasta", 1_800_000_123L), PhoneState.Timer("timer 3", 1_800_000_200L), PhoneState.Timer("reminder: flip the steaks", 1_800_000_300L)), timers)
    }

    @Test
    fun settingsAreOmittedWhenNotShared() {
        val s = listOf(PhoneState.Setting("units", "Units", "Speech", "metric"))
        assertEquals(1, json(input().copy(settings = s)).getJSONArray("settings").length())
        val off = json(input().copy(settings = s, share = PhoneState.Share(settings = false)))
        assertFalse(off.has("settings"))
        assertTrue("installed apps are still sent", off.getJSONArray("apps").length() > 0)
    }

    @Test
    fun personalityAndAboutMeAreCappedAndOnlySentWhenNotEmpty() {
        assertFalse(json(input()).has("personality")); assertFalse(json(input()).has("about_me"))
        val j = json(input().copy(personality = "x".repeat(1500), aboutMe = "Line one\nline two"))
        assertEquals(PhoneState.MAX_TEXT, j.getString("personality").length)
        assertEquals("Line one\nline two", j.getString("about_me"))
    }
}
