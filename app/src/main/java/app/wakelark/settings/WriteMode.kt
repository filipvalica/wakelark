package app.wakelark.settings

/**
 * How the assistant's writes (notes, files) are confirmed, sent on every request as the
 * `x-write-mode` header: "confirm" (ask first, the default) or "undo:N" (write at once, and
 * the server keeps the last write undoable for N seconds). N is the Cancel window slider, so
 * there is one "how long do I have to say undo" setting, not two.
 */
object WriteMode {
    const val HEADER = "x-write-mode"
    const val CONFIRM = "confirm"
    const val UNDO = "undo"
    /** The Cancel window slider's range, in seconds. */
    const val MIN_SECONDS = 3
    const val MAX_SECONDS = 10

    /** A stored value as one of the two modes; anything unknown is the safe one. */
    fun clean(v: String?): String = if (v == UNDO) UNDO else CONFIRM

    fun header(mode: String?, seconds: Int): String =
        if (clean(mode) == UNDO) "$UNDO:${seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)}" else CONFIRM
}
