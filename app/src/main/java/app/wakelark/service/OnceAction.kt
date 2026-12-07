package app.wakelark.service

import java.util.concurrent.atomic.AtomicBoolean

/** Runs [action] at most once, from whichever of several paths (speech finished, talked over) gets there first. */
class OnceAction(private val action: () -> Unit) {
    private val done = AtomicBoolean(false)
    fun run() { if (done.compareAndSet(false, true)) action() }
}
