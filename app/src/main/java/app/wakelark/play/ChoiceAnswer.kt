package app.wakelark.play

import app.wakelark.util.SpokenText

/**
 * The answer to "Which app, A or B?" or "Did you mean A or B?": which option, or none.
 * "The first one", "second", "spotify", "the other one" pick; "neither", "no", "cancel" drop it.
 * Anything else is a new request and returns [NotAnAnswer].
 */
object ChoiceAnswer {
    sealed interface Result {
        data class Pick(val index: Int) : Result
        object Neither : Result
        object NotAnAnswer : Result
    }

    private val FIRST = Regex("^(?:the )?(?:first|1st|one|number one|1|former)(?: one| option)?$")
    private val SECOND = Regex("^(?:the )?(?:second|2nd|two|number two|2|latter|other|other one)(?: one| option)?$")
    private val THIRD = Regex("^(?:the )?(?:third|3rd|three|number three|3)(?: one| option)?$")
    /** The answer to a one-option "Did you mean X?". */
    private val YES = Regex("^(?:yes|yeah|yep|yup|sure|ok|okay|correct|right|that one|that's it|that's right|exactly|please|do it)(?: please)?$")
    private val NEITHER = Regex("^(?:neither|none|none of them|no|nope|nothing|cancel|never mind|nevermind|forget it)(?: of them| one)?$")

    fun parse(utterance: String, options: List<String>): Result {
        val said = SpokenText.norm(utterance)
            .replace(Regex("^(?:um |uh |the answer is |i meant |i mean |i said |use |play it on |on )+"), "").replace(Regex(" (?:please|thanks)$"), "")
        if (said.isEmpty()) return Result.NotAnAnswer
        if (NEITHER.matches(said)) return Result.Neither
        if (options.size == 1 && YES.matches(said)) return Result.Pick(0)
        val ordinal = when {
            FIRST.matches(said) -> 0
            SECOND.matches(said) -> 1
            THIRD.matches(said) -> 2
            else -> -1
        }
        if (ordinal in options.indices) return Result.Pick(ordinal)
        if (said.split(' ').size > 5) return Result.NotAnAnswer
        val bare = said.replace(Regex(" one$"), "")
        val entries = options.mapIndexed { i, label -> AppEntry(label, i.toString()) }
        return when (val r = AppMatcher.match(bare, entries)) {
            is AppMatcher.Result.One -> Result.Pick(r.app.pkg.toInt())
            else -> Result.NotAnAnswer
        }
    }

    /** "Which app, A or B?" / "A, B or C?" spoken once. */
    fun question(options: List<String>): String = "Which app, ${options.dropLast(1).joinToString(", ")} or ${options.last()}?"
}
