package app.wakelark.play

import app.wakelark.media.MediaCommand

/**
 * "Play Nelly's greatest hits", "play jazz on Spotify", "put on some Beatles", "listen to the
 * Daily podcast", "play the latest episode of Hardcore History", "resume my book on Audible".
 *
 * [query] is what was asked for, as said; empty means "anything" or "carry on" (the player
 * decides). [serviceWords] is the app as said ("youtube music"), null when none was named.
 * Bare "play", "resume", "play music" and "play the next song" are NOT here: they stay with
 * [MediaCommand] and its media keys. Questions about the topic ("what is a good alarm app")
 * and sentences that only contain the verb ("play is a word", "listen to me") are not here
 * either; they go to the assistant. Vague asks ("play something for a road trip") also go to
 * the assistant, which picks a query and sends it back as `[[do: play ...]]`.
 *
 * Pure Kotlin, table-tested; [PlayTargets] picks the app and [PlayLauncher] does the Android side.
 */
data class PlayCommand(
    val query: String,
    val serviceWords: String? = null,
    val kind: Kind = Kind.MUSIC,
    val focus: Focus = Focus.ANY,
    val artist: String? = null,
    /** "the latest episode of X": the query is the show. */
    val latest: Boolean = false,
) {
    /** The `MediaStore.EXTRA_MEDIA_FOCUS` values; the "item" type with a wildcard means anything. */
    enum class Focus(val contentType: String) {
        ANY("vnd.android.cursor.item/*"),
        SONG("vnd.android.cursor.item/audio"),
        ARTIST("vnd.android.cursor.item/artist"),
        ALBUM("vnd.android.cursor.item/album"),
        PLAYLIST("vnd.android.cursor.item/playlist"),
        GENRE("vnd.android.cursor.item/genre"),
    }

    /** What goes into SearchManager.QUERY: the words an app can search for. */
    val searchQuery: String get() = if (latest) "$query latest episode" else query

    /** True when nothing specific was asked for: resume or play anything. */
    val isAnything: Boolean get() = query.isEmpty()

    /**
     * The intent and play-from-search extras, by their string keys (the MediaStore constants),
     * so a table test can read them without Android.
     */
    fun extras(): Map<String, String> = buildMap {
        put(EXTRA_FOCUS, focus.contentType)
        when (focus) {
            Focus.SONG -> { put("android.intent.extra.title", query); artist?.let { put("android.intent.extra.artist", it) } }
            Focus.ARTIST -> put("android.intent.extra.artist", artist ?: query)
            Focus.ALBUM -> { put("android.intent.extra.album", query); artist?.let { put("android.intent.extra.artist", it) } }
            Focus.PLAYLIST -> put("android.intent.extra.playlist", query)
            Focus.GENRE -> put("android.intent.extra.genre", query)
            Focus.ANY -> Unit
        }
    }

    /** What the phone says, once, before the music starts. */
    fun report(appName: String): String = when {
        latest -> "Playing the latest episode of $query on $appName."
        query.isEmpty() -> when (kind) {
            Kind.MUSIC -> "Playing music on $appName."
            Kind.PODCAST -> "Playing your podcast on $appName."
            Kind.AUDIOBOOK -> "Playing your audiobook on $appName."
        }
        else -> "Playing $query on $appName."
    }

    /** The notification title and the spoken line when the app cannot be started from here. */
    fun tapTitle(appName: String): String = if (query.isEmpty()) "Play on $appName" else "Play $query on $appName"

    companion object {
        const val EXTRA_FOCUS = "android.intent.extra.focus"

        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so|hey) )*(?:(?:can|could|would|will) you |please |i want to |i'd like to |i wanna |let's |lets )*", RegexOption.IGNORE_CASE)
        private val VERBS = Regex("^(play|put on|listen to|resume|start playing)(?: me)? (.+)$", RegexOption.IGNORE_CASE)
        private val POLITE = Regex("(?: (?:please|for me|now|isaac|thanks|thank you))+$", RegexOption.IGNORE_CASE)

        /** Typed names the user hears from the phone and the table reads from: no quotes, no stray marks. */
        private fun clean(s: String) = s.replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}' &\\-]"), " ")
            .replace(Regex("\\s+"), " ").trim().replace(LEAD, "").trim()

        /** Not music: games, instruments, idioms, pronouns. "play is a word" ends here. */
        private val BAD_START = Regex(
            "^(?:is|are|was|were|am|be|been|it|that|this|these|those|them|they|again|back|along|around|with|for|at|in|on|off|up|down|over|out|" +
                "games?|a game|the game|ball|catch|fetch|tag|chess|cards|poker|golf|tennis|soccer|football|basketball|baseball|hockey|" +
                "videos?|the video|dead|dumb|nice|fair|safe|hooky|hard to get|" +
                // Things that are said or kept, not music (the recording, a voicemail, the last message).
                "(?:the |my |a |an )?(?:(?:last|latest|new|old|next|first|saved|audio|voice) )*(?:recordings?|voicemails?|messages?|texts?|notes?|clips?|memos?)(?=\\s*$|\\s+(?:from|that|i|you|he|she|we|they|on|in my)\\b)|" +
                "(?:twenty|20|\\d+) questions|(?:\\w+ )?questions|devil|(?:the )?odds|hide and seek|trivia|quiz|" +
                "an? (?:\\w+ )?game|(?:the )?(?:word|board|card|party|mind) game|" +
                "(?:the )?(?:piano|guitar|drums?|violin|flute|trumpet|saxophone|harmonica|ukulele|keyboard)|" +
                "an? (?:joke|trick|prank|role|part)|(?:the )?(?:fool|part|role|field)|you|your|me|us|him|her)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val BAD_LISTEN = Regex(
            "^(?:me|you|him|her|us|them|it|this|that|these|those|what|how|why|when|where|who|which|your|to|" +
                "my (?:voice|heart|gut|body|mom|dad|mother|father|wife|husband|kids|instincts)|the (?:instructions|directions|rules|teacher|doctor|kids|sound|noise|engine|rain|wind|news))\\b",
            RegexOption.IGNORE_CASE,
        )
        private val VAGUE_LONG = Regex("^(?:something|anything|whatever|surprise me)\\b.+", RegexOption.IGNORE_CASE)
        private val VAGUE = Regex("^(?:some |any |an? )?(?:song|tune|track|music|songs?|tunes|tracks|audio|something|anything|whatever|stuff|my music|the music|my songs|something good|something else)$", RegexOption.IGNORE_CASE)
        private val MUSIC_CUE = Regex(
            "\\b(?:music|songs?|playlist|album|radio|station|podcasts?|episode|audiobook|tunes|mix|hits|jazz|rock|pop|country|classical|metal|blues|lofi|lo-fi|hip hop|rap|reggae|punk|soul|funk|gospel)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val GENRES = "jazz|rock|pop|country|classical|metal|blues|lofi|lo-fi|hip hop|rap|reggae|techno|house music|edm|r&b|folk|indie|punk|soul|funk|gospel|disco|classic rock|heavy metal|christmas|holiday|party|workout|study|sleep|ambient"

        // "episode" or "podcast" must be said: "the last of us" and "the new from Adele" are not "latest episode of ...".
        private val LATEST = Regex("^(?:the )?(?:latest|newest|most recent|last|new)(?: episode| ep)(?: of| from) (.+?)(?: podcast)?$", RegexOption.IGNORE_CASE)
        private val LATEST_PODCAST = Regex("^(?:the )?(?:latest|newest|most recent|last|new)(?: of| from) (.+?) podcast$", RegexOption.IGNORE_CASE)
        private val PODCAST_FIRST = Regex("^(?:the )?podcast (.+)$", RegexOption.IGNORE_CASE)
        private val PODCAST_LAST = Regex("^(?:the |my )?(.+?) podcast$", RegexOption.IGNORE_CASE)
        private val PODCAST_BARE = Regex("^(?:my |the |a )?(?:podcasts?|episode|next episode|new episode)$", RegexOption.IGNORE_CASE)
        private val BOOK_BARE = Regex("^(?:my |the |an? )?(?:audio ?books?|books?|current audio ?book|current book)$", RegexOption.IGNORE_CASE)
        private val BOOK_FIRST = Regex("^(?:the )?audio ?book (.+)$", RegexOption.IGNORE_CASE)
        private val BOOK_LAST = Regex("^(?:the |my )?(.+?) audio ?book$", RegexOption.IGNORE_CASE)

        private val BY = Regex("^(.+?) by (.+)$", RegexOption.IGNORE_CASE)
        private val ARTIST_OF = Regex("^(?:some |any )?(?:songs?|music|tracks?|tunes|stuff|hits) (?:by|from) (.+)$", RegexOption.IGNORE_CASE)
        private val ALBUM_FIRST = Regex("^(?:the )?album (.+)$", RegexOption.IGNORE_CASE)
        private val ALBUM_LAST = Regex("^(?:the )?(.+?) album$", RegexOption.IGNORE_CASE)
        private val PLAYLIST_FIRST = Regex("^(?:the )?playlist (.+)$", RegexOption.IGNORE_CASE)
        private val PLAYLIST_LAST = Regex("^(?:the )?(.+?) playlist$", RegexOption.IGNORE_CASE)
        private val ARTIST_FIRST = Regex("^(?:the )?(?:artist|band) (.+)$", RegexOption.IGNORE_CASE)
        private val SONG_FIRST = Regex("^(?:the )?(?:song|track) (.+)$", RegexOption.IGNORE_CASE)
        private val GENRE = Regex("^(?:some |any )?($GENRES)(?: music| songs| playlist)?$", RegexOption.IGNORE_CASE)

        private fun serviceRegex(extra: List<String>): Regex {
            val alt = MusicServices.aliasAlternation(extra)
            return Regex("^(?:(.*?)\\s+)?(?:on|in|using|with|through|via|from)\\s+(?:the |my )?($alt)(?: music)?(?: app)?$", RegexOption.IGNORE_CASE)
        }
        private fun bareServiceRegex(extra: List<String>) = Regex("^(?:the )?(${MusicServices.aliasAlternation(extra)})(?: app)?$", RegexOption.IGNORE_CASE)

        /**
         * The play request [utterance] is, or null when it is anything else. [allExtraApps]: the
         * labels of installed play-from-search apps not in the table; generic-only labels are dropped
         * (InstalledPlayApps.usable), so "play X on <label>" can name the rest.
         */
        fun parse(utterance: String, allExtraApps: List<String> = InstalledPlayApps.labels): PlayCommand? {
            val extraApps = InstalledPlayApps.usable(allExtraApps)
            val said = clean(utterance)
            if (said.isEmpty() || said.split(' ').size > 22) return null
            val m = VERBS.matchEntire(said) ?: return null
            val verb = m.groupValues[1].lowercase()
            var rest = m.groupValues[2].replace(POLITE, "").trim()
            if (rest.isEmpty()) return null

            var serviceWords: String? = null
            val named = serviceRegex(extraApps).matchEntire(rest)
            if (named != null) {
                serviceWords = named.groupValues[2].lowercase()
                rest = named.groupValues[1].trim()
            } else bareServiceRegex(extraApps).matchEntire(rest)?.let { serviceWords = it.groupValues[1].lowercase(); rest = "" }
            if (serviceWords != null && rest.isEmpty()) {
                // "play on Spotify", "play Spotify": carry on in that app.
                return PlayCommand("", serviceWords)
            }

            val kinded = kindOf(rest)
            if (kinded != null) return gate(verb, kinded, serviceWords, rest)

            // Plain "play music", "resume the book", "play the next song": the media keys do these.
            if (serviceWords == null && MediaCommand.parse(said) != null) return null
            if (VAGUE_LONG.matches(rest)) return null
            if (VAGUE.matches(rest)) return if (verb == "resume") null else PlayCommand("", serviceWords)

            if (BAD_START.containsMatchIn(rest)) return null
            if (verb == "listen to" && BAD_LISTEN.containsMatchIn(rest)) return null
            if (rest.split(' ').size > 12) return null
            return gate(verb, withFocus(rest, serviceWords), serviceWords, rest)
        }

        /** Podcast and audiobook phrasings. Null when [rest] is not about either. */
        private fun kindOf(rest: String): PlayCommand? {
            PODCAST_BARE.matchEntire(rest)?.let { return PlayCommand("", kind = Kind.PODCAST) }
            BOOK_BARE.matchEntire(rest)?.let { return PlayCommand("", kind = Kind.AUDIOBOOK) }
            LATEST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), kind = Kind.PODCAST, latest = true) }
            LATEST_PODCAST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), kind = Kind.PODCAST, latest = true) }
            PODCAST_FIRST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), kind = Kind.PODCAST) }
            PODCAST_LAST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), kind = Kind.PODCAST) }
            BOOK_FIRST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), kind = Kind.AUDIOBOOK) }
            BOOK_LAST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), kind = Kind.AUDIOBOOK) }
            return null
        }

        /** "<title> by <artist>" with the artist, or just the title. */
        private fun byArtist(text: String, service: String?, focus: Focus): PlayCommand {
            val by = BY.matchEntire(text.trim())
            return if (by != null) PlayCommand(by.groupValues[1].trim(), service, focus = focus, artist = by.groupValues[2].trim())
            else PlayCommand(text.trim(), service, focus = focus)
        }

        private fun withFocus(raw: String, service: String?): PlayCommand {
            val rest = raw.replace(Regex("^(?:me |some |any |an? )+", RegexOption.IGNORE_CASE), "").trim()
            ARTIST_OF.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), service, focus = Focus.ARTIST, artist = it.groupValues[1].trim()) }
            ALBUM_FIRST.matchEntire(rest)?.let { return byArtist(it.groupValues[1], service, Focus.ALBUM) }
            PLAYLIST_FIRST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), service, focus = Focus.PLAYLIST) }
            ARTIST_FIRST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), service, focus = Focus.ARTIST, artist = it.groupValues[1].trim()) }
            SONG_FIRST.matchEntire(rest)?.let { return byArtist(it.groupValues[1], service, Focus.SONG) }
            GENRE.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), service, focus = Focus.GENRE) }
            ALBUM_LAST.matchEntire(rest)?.let { return byArtist(it.groupValues[1], service, Focus.ALBUM) }
            PLAYLIST_LAST.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), service, focus = Focus.PLAYLIST) }
            BY.matchEntire(rest)?.let { return PlayCommand(it.groupValues[1].trim(), service, focus = Focus.SONG, artist = it.groupValues[2].trim()) }
            return PlayCommand(rest, service)
        }

        /**
         * "put on" and "resume" are everyday words with other meanings ("put on the brakes",
         * "resume the timer"): they count only with a service, a kind, or a music word. "listen to"
         * is filtered earlier by BAD_LISTEN instead.
         */
        private fun gate(verb: String, cmd: PlayCommand, service: String?, rest: String): PlayCommand? {
            val c = if (service != null) cmd.copy(serviceWords = service) else cmd
            val cued = service != null || c.kind != Kind.MUSIC || c.focus != Focus.ANY || MUSIC_CUE.containsMatchIn(rest)
            return if (verb == "put on" || verb == "resume") c.takeIf { cued } else c
        }
    }
}

/** Labels of installed apps that handle play-from-search and are not in [MusicServices]; set by the service, read by [PlayCommand.parse]. */
object InstalledPlayApps {
    @Volatile var labels: List<String> = emptyList()

    /** Words that name a kind of app, not an app: an OEM app labelled "Music" must not capture "play music". */
    private val GENERIC = setOf("music", "radio", "podcast", "podcasts", "audio", "player", "songs", "song", "tracks", "media", "sound", "play", "books", "audiobooks", "audiobook", "app", "the", "my")

    /** The labels that may be named in a request: a label made only of generic words is dropped. */
    fun usable(all: List<String>): List<String> = all.filterNot { l ->
        val w = AppMatcher.words(l)
        w.isEmpty() || w.all { it in GENERIC }
    }
}
