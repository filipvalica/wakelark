package app.wakelark.service

import java.io.File

/** Shared helpers for the *GuardTest classes that read the Kotlin source as text. */
object SourceGuard {
    fun src(path: String) = File("src/main/java/app/wakelark/$path").readText()

    /** The text of `fun name(` up to the next member function, so a guard looks at one function only. */
    fun fn(text: String, name: String): String {
        val start = text.indexOf("fun $name(")
        require(start >= 0) { "no fun $name" }
        val next = Regex("\n    (private |override |internal )?(suspend )?fun ").find(text, start + 10)?.range?.first ?: text.length
        return text.substring(start, next)
    }
}

/*
 * Slices for the source-reading tests. Kotlin's substringAfter/Before return the whole text when the
 * marker is missing, so after a function moves a slice silently reads the full file and the test
 * still passes. These fail instead.
 */
fun String.sliceAfter(marker: String): String { require(marker in this) { "marker gone: $marker" }; return substringAfter(marker) }
fun String.sliceAfterLast(marker: String): String { require(marker in this) { "marker gone: $marker" }; return substringAfterLast(marker) }
fun String.sliceBefore(marker: String): String { require(marker in this) { "marker gone: $marker" }; return substringBefore(marker) }
