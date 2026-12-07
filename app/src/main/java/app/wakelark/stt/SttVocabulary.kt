package app.wakelark.stt

/**
 * Words Google STT should lean toward: names, places and tools that come up in voice
 * conversations and that a general-purpose recognizer garbles. Passed as
 * EXTRA_BIASING_STRINGS (a hint, not a guarantee). Keep it short and distinctive;
 * common English words here only skew ordinary speech.
 *
 * The built-in list is only the assistant's own name and wake phrase (settings), nothing else:
 * product names such as "Claude" are not hard-coded; add them under Words it mishears or below. Each install adds its own
 * names in the gitignored local.properties, comma-separated:
 *   voice.sttVocabulary=Alice,Springfield,Acme
 * Mishears a hint cannot fix are better corrected on the server, which needs no rebuild.
 */
object SttVocabulary {
    private val LOCAL: List<String> = app.wakelark.BuildConfig.STT_VOCABULARY
        .split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** The assistant's own name first (it is in nearly every request), then its wake phrase, then this install's own terms. */
    fun terms(assistantName: String, wakePhrase: String = ""): List<String> =
        (listOf(assistantName, wakePhrase.trim()) + LOCAL).filter { it.isNotBlank() }.distinct()
}
