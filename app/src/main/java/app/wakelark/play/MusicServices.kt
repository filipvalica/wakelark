package app.wakelark.play

/** What a service is for. A service with no kinds is only used when it is named ("play X on YouTube"). */
enum class Kind { MUSIC, PODCAST, AUDIOBOOK }

/**
 * One audio service the phone knows by name: the display name, the ways people say it, the
 * Android package, and what it plays. [searchable] services take a spoken query; the others
 * (Audible, Libby) are opened or resumed but cannot be searched from outside.
 */
data class MusicService(
    val name: String,
    val aliases: List<String>,
    val pkg: String,
    val kinds: Set<Kind>,
    val searchable: Boolean = true,
)

/**
 * The table of known services. Adding a service is one row here plus its package in the
 * manifest `<queries>` (a test keeps the two in step): Android 11+ hides other apps that are
 * not named there. Apps that are not in this table but handle play-from-search are found at
 * run time and matched by their label.
 */
object MusicServices {
    val ALL: List<MusicService> = listOf(
        MusicService("YouTube Music", listOf("youtube music", "you tube music", "yt music", "google music", "google play music", "google podcasts"),
            "com.google.android.apps.youtube.music", setOf(Kind.MUSIC, Kind.PODCAST)),
        MusicService("Spotify", listOf("spotify"), "com.spotify.music", setOf(Kind.MUSIC, Kind.PODCAST, Kind.AUDIOBOOK)),
        MusicService("Amazon Music", listOf("amazon music", "prime music", "amazon"), "com.amazon.mp3", setOf(Kind.MUSIC)),
        MusicService("Apple Music", listOf("apple music", "itunes"), "com.apple.android.music", setOf(Kind.MUSIC)),
        MusicService("Pandora", listOf("pandora"), "com.pandora.android", setOf(Kind.MUSIC)),
        MusicService("Deezer", listOf("deezer"), "deezer.android.app", setOf(Kind.MUSIC)),
        MusicService("Tidal", listOf("tidal"), "com.aspiro.tidal", setOf(Kind.MUSIC)),
        MusicService("SoundCloud", listOf("soundcloud", "sound cloud"), "com.soundcloud.android", setOf(Kind.MUSIC)),
        MusicService("YouTube", listOf("youtube", "you tube"), "com.google.android.youtube", emptySet()),
        MusicService("Pocket Casts", listOf("pocket casts", "pocketcasts"), "au.com.shiftyjelly.pocketcasts", setOf(Kind.PODCAST)),
        MusicService("Podcast Addict", listOf("podcast addict"), "com.bambuna.podcastaddict", setOf(Kind.PODCAST)),
        MusicService("Audible", listOf("audible"), "com.audible.application", setOf(Kind.AUDIOBOOK), searchable = false),
        MusicService("Libby", listOf("libby", "overdrive"), "com.overdrive.mobile.android.mediaconsole", setOf(Kind.AUDIOBOOK), searchable = false),
    )

    /** Lowercase words only: punctuation gone, "the" and "my" and a trailing "app" dropped. */
    fun norm(s: String): String = s.lowercase().replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}' ]"), " ")
        .replace(Regex("\\s+"), " ").trim()
        .replace(Regex("^(?:the |my )+"), "").replace(Regex(" app$"), "").trim()

    fun byPhrase(phrase: String): MusicService? {
        val p = norm(phrase)
        return ALL.firstOrNull { s -> p in s.aliases }
    }

    /** Every spoken alias, longest first, as a regex alternation ("youtube music" before "youtube"). */
    fun aliasAlternation(extra: List<String> = emptyList()): String =
        (ALL.flatMap { it.aliases } + extra.map { norm(it) }.filter { it.isNotEmpty() })
            .distinct().sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
}
