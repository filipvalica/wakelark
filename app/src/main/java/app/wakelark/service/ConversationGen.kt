package app.wakelark.service

/**
 * A counter that moves every time the conversation ends. A delayed post captures the value when
 * it is scheduled and runs only if the value is the same when it fires, so a line queued for
 * 600 or 1200 ms does not start a new conversation after the voice button, a call or an error
 * ended the one it belonged to.
 */
class ConversationGen {
    @Volatile
    var value: Int = 0
        private set

    /** The conversation just ended (or a new one began): everything scheduled before is stale. */
    @Synchronized
    fun bump(): Int {
        value++
        return value
    }

    fun isCurrent(captured: Int): Boolean = captured == value

    /** [block] wrapped so that it runs only if no [bump] happens between now and the call. */
    fun guard(block: () -> Unit): () -> Unit {
        val captured = value
        return { if (isCurrent(captured)) block() }
    }
}

/** A Kotlin lambda as the [Runnable] a Handler wants. */
fun (() -> Unit).asRunnable(): Runnable = Runnable { this() }
