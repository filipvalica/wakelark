package app.wakelark.play

/**
 * What "open <name>" does, decided from the words, the installed apps and the list of apps the
 * assistant may open. Pure, so the table of cases is tested.
 *
 * The user's own words open any app. The assistant's `[[do: open X]]` ([fromAssistant]) opens only
 * apps on the list; any other installed app is reported as not on the list, with the way to add it.
 * A name that matches nothing stays on the phone with the closest labels as suggestions, because
 * the assistant cannot see which apps are installed. Only a long name or "start" and "run"
 * (sentences more often than apps) still go to the assistant, as before, and never when the
 * assistant sent the words itself.
 */
object OpenAppPolicy {
    sealed interface Decision {
        data class Open(val app: AppEntry) : Decision
        data class Ask(val a: AppEntry, val b: AppEntry) : Decision
        data class NotOnList(val app: AppEntry) : Decision
        /** Nothing matched; [options] holds up to two close labels to offer (may be empty). */
        data class NotFound(val name: String, val options: List<AppEntry>) : Decision
        object ToAssistant : Decision
    }

    fun decide(cmd: OpenAppCommand, apps: List<AppEntry>, allowedPkgs: Set<String>, fromAssistant: Boolean): Decision {
        if (!fromAssistant) return when (val r = AppMatcher.match(cmd.name, apps, strict = true)) {
            is AppMatcher.Result.One -> Decision.Open(r.app)
            is AppMatcher.Result.Close -> Decision.Ask(r.a, r.b)
            AppMatcher.Result.None ->
                if (OpenAppCommand.noMatchGoesToAssistant(cmd)) Decision.ToAssistant
                else Decision.NotFound(cmd.name, AppMatcher.suggest(cmd.name, apps))
        }
        when (val r = AppMatcher.match(cmd.name, apps.filter { it.pkg in allowedPkgs }, strict = true)) {
            is AppMatcher.Result.One -> return Decision.Open(r.app)
            is AppMatcher.Result.Close -> return Decision.Ask(r.a, r.b)
            AppMatcher.Result.None -> Unit
        }
        return when (val r = AppMatcher.match(cmd.name, apps, strict = true)) {
            is AppMatcher.Result.One -> Decision.NotOnList(r.app)
            is AppMatcher.Result.Close -> Decision.NotOnList(r.a)
            AppMatcher.Result.None -> Decision.NotFound(cmd.name, AppMatcher.suggest(cmd.name, apps))
        }
    }

    fun notOnList(label: String) = "$label isn't on your list of apps the assistant can open. You can add it in Settings."

    /** "I couldn't find X." plus "Did you mean Y or Z?" when there is something close. */
    fun notFound(name: String, options: List<AppEntry>): String = OpenAppCommand.noMatch(name) + when (options.size) {
        0 -> ""
        1 -> " Did you mean ${options[0].label}?"
        else -> " " + OpenAppCommand.closeQuestion(options[0].label, options[1].label)
    }
}
