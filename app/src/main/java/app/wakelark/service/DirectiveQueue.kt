package app.wakelark.service

/**
 * The phone commands of one reply, run one after another (v0.75). Before, only the first [[do: ...]] of a reply ran:
 * "delete the 3:21 and the 3:22 alarm" came back as two tags and left the 3:22 one set (car test 2026-11-22).
 *
 * [start] takes a reply's commands in order (repeats dropped, at most [MAX]) and returns the first to run now; the
 * rest wait for [next], which the service asks for when the command before has finished speaking its result. A new
 * request from the user, or a command that went to the assistant, ends the queue ([drop]). Pure Kotlin.
 */
class DirectiveQueue {
    private val rest = ArrayDeque<String>()

    val size: Int get() = rest.size

    fun start(commands: List<String>): String? {
        rest.clear()
        val all = commands.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX)
        rest.addAll(all.drop(1))
        return all.firstOrNull()
    }

    fun next(): String? = rest.removeFirstOrNull()

    /** Ends the queue; the number dropped, for the log. */
    fun drop(): Int = rest.size.also { rest.clear() }

    companion object {
        const val MAX = 5
    }
}
