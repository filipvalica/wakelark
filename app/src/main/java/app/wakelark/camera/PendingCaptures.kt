package app.wakelark.camera

/**
 * Every capture the camera screen accepted gets exactly one answer. Until 2026-10-29 "take a
 * photo" in camera mode posted the shot to the main thread, and a screen closed in between
 * (close button, idle timeout) dropped the post with its callbacks: the service never heard
 * back and stayed mid-turn with the mic shut. [track] wraps a callback so it runs
 * at most once; [failAll] answers whatever is still open with null when the screen goes.
 * Pure (no Android), so the rule is unit-tested. Called on the main thread; synchronized
 * anyway because CameraX may answer on its own executor.
 */
class PendingCaptures<T> {
    private val open = LinkedHashSet<Once<T>>()

    val size: Int @Synchronized get() = open.size

    /** The callback to hand the camera: the first call wins, later ones (and a late answer after [failAll]) are dropped. */
    @Synchronized
    fun track(done: (T?) -> Unit): (T?) -> Unit {
        val once = Once<T>(done)
        open.add(once)
        return { v -> if (claim(once)) once.done(v) }
    }

    /** The screen is going: every capture still waiting is answered with null, once. */
    fun failAll() {
        val waiting = synchronized(this) { open.toList().also { open.clear() } }
        waiting.forEach { it.done(null) }
    }

    @Synchronized
    private fun claim(once: Once<T>): Boolean = open.remove(once)

    private class Once<T>(val done: (T?) -> Unit)
}

/**
 * A callback that runs once, whichever comes first: the real answer or a timeout. The service
 * side of the same fix: a capture that never answers (a camera stack that drops it) must
 * still end the turn. Pure, so the race is unit-tested.
 */
class OnceCallback<T>(private val done: (T?) -> Unit) {
    private var fired = false

    /** True if this call ran [done]; false if an earlier call already did. */
    @Synchronized
    fun complete(v: T?): Boolean {
        if (fired) return false
        fired = true
        done(v)
        return true
    }
}
