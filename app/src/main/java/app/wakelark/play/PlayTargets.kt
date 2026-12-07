package app.wakelark.play

/**
 * An installed app that can play audio for a spoken request. [service] is its row in
 * [MusicServices] when it has one; [handlesSearch] is true when it answers
 * MEDIA_PLAY_FROM_SEARCH; [hasLauncher] when it can at least be opened.
 */
data class PlayApp(
    val pkg: String,
    val label: String,
    val service: MusicService? = null,
    val handlesSearch: Boolean = false,
    val hasLauncher: Boolean = true,
) {
    val kinds: Set<Kind> get() = service?.kinds ?: if (handlesSearch) setOf(Kind.MUSIC) else emptySet()
    val name: String get() = service?.name ?: label
}

/** What the chooser may look at. [sessions]: packages with an active media session, most important first. */
data class PlayEnv(
    val installed: List<PlayApp>,
    val sessions: List<String> = emptyList(),
    /** The "Music app" setting: a package, or empty for Automatic. */
    val setting: String = "",
)

/**
 * Which app plays a request ([PlayCommand]). Pure, so the order of the rules is tested.
 *
 * A named service wins. Otherwise the pool is the apps that suit the kind (music, podcast,
 * audiobook; a dedicated podcast or audiobook app first, then any music app that does them).
 * From the pool: the "Music app" setting, then the app with the most recent media session, then
 * the only app there is, else ask which one (at most three named).
 */
object PlayTargets {
    sealed interface Target {
        data class Use(val app: PlayApp) : Target
        data class Ask(val options: List<PlayApp>) : Target
        /** The named service is not installed; [name] is how to say it. */
        data class NotInstalled(val name: String) : Target
        object NoApp : Target
    }

    /**
     * Bare "play" starts the known music app instead of the media key only when "no player has a
     * session" can be trusted (notification access granted) and a screen may open now.
     */
    fun takeOverBarePlay(hasNotificationAccess: Boolean, sessionCount: Int, canOpenNow: Boolean): Boolean =
        hasNotificationAccess && sessionCount == 0 && canOpenNow

    fun choose(cmd: PlayCommand, env: PlayEnv): Target {
        cmd.serviceWords?.let { return named(it, env) }
        val pool = poolFor(cmd.kind, env.installed)
        if (pool.isEmpty()) return Target.NoApp
        return pick(pool, env)
    }

    private fun named(words: String, env: PlayEnv): Target {
        val service = MusicServices.byPhrase(words)
        if (service != null) {
            return env.installed.firstOrNull { it.pkg == service.pkg }?.let { Target.Use(it) } ?: Target.NotInstalled(service.name)
        }
        val labels = env.installed.map { AppEntry(it.label, it.pkg) }
        val hit = when (val r = AppMatcher.match(words, labels)) {
            is AppMatcher.Result.One -> r.app
            is AppMatcher.Result.Close -> return Target.Ask(listOf(r.a, r.b).mapNotNull { e -> env.installed.firstOrNull { it.pkg == e.pkg } })
            AppMatcher.Result.None -> null
        }
        return hit?.let { h -> env.installed.firstOrNull { it.pkg == h.pkg } }?.let { Target.Use(it) } ?: Target.NotInstalled(words)
    }

    /** The apps that suit [kind]; a dedicated app for a podcast or book beats a music app that also does them. */
    fun poolFor(kind: Kind, installed: List<PlayApp>): List<PlayApp> {
        val music = installed.filter { Kind.MUSIC in it.kinds }
        if (kind == Kind.MUSIC) return music
        val dedicated = installed.filter { it.kinds == setOf(kind) }
        if (dedicated.isNotEmpty()) return dedicated
        val also = installed.filter { kind in it.kinds }
        return also.ifEmpty { music }
    }

    /** Known services first, then the rest by label. */
    private val KNOWN_FIRST = compareBy<PlayApp>({ it.service == null }, { MusicServices.ALL.indexOf(it.service) }, { it.label.lowercase() })

    private fun pick(pool: List<PlayApp>, env: PlayEnv): Target {
        pool.firstOrNull { it.pkg == env.setting }?.let { return Target.Use(it) }
        for (pkg in env.sessions) pool.firstOrNull { it.pkg == pkg }?.let { return Target.Use(it) }
        if (pool.size == 1) return Target.Use(pool[0])
        // Known services first, then the rest by label, so the same two are always offered.
        val ordered = pool.sortedWith(KNOWN_FIRST)
        return Target.Ask(ordered.take(3))
    }

    /** The "Music app" choices in Settings: apps that can play music, known services first. */
    fun musicChoices(installed: List<PlayApp>): List<PlayApp> = poolFor(Kind.MUSIC, installed)
        .sortedWith(KNOWN_FIRST)
}
