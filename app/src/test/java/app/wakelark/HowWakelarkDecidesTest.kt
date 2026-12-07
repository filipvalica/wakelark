package app.wakelark

import app.wakelark.commands.EndPhrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/HOW-WAKELARK-DECIDES.md lists the app's fixed rules with their numbers. This test reads the
 * constants table and checks each value against the source file named on its row, so the page cannot
 * drift from the code. A row is: | Owner.NAME | value | meaning | file |.
 */
class HowWakelarkDecidesTest {
    private val root: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .first { File(it, "docs/HOW-WAKELARK-DECIDES.md").exists() }
    private val page = File(root, "docs/HOW-WAKELARK-DECIDES.md").readText()

    private data class Row(val constant: String, val value: String, val file: String)

    private val cells: List<List<String>> = page.lineSequence()
        .filter { it.startsWith("| ") && !it.startsWith("| ---") && !it.startsWith("| Constant") }
        .map { line -> line.trim().trim('|').split(" | ").map { it.trim() } }
        .toList()
    private val rows: List<Row> = cells.filter { it.size == 4 }.map { Row(it[0], it[1], it[3]) }

    @Test
    fun noTableRowIsMalformed() {
        val bad = cells.filter { it.size != 4 }
        assertTrue("rows that do not have 4 cells: $bad", bad.isEmpty())
    }

    /** The name the code uses: the last word of "Owner.NAME", or the name in brackets for an env-style row. */
    private fun nameOf(constant: String): String {
        Regex("\\(([A-Za-z0-9_]+)\\)").find(constant)?.let { return it.groupValues[1] }
        return constant.substringBefore(' ').substringAfterLast('.')
    }

    /** The first numeric declaration or assignment of [name] in [text], as a number. */
    private fun valueIn(text: String, name: String): Double? {
        val re = Regex("(?<![A-Za-z0-9_])" + Regex.escape(name) + "\\s*(?::\\s*[\\w<>?]+)?\\s*=(?!=)\\s*([0-9][0-9_.LfF* ]*)")
        for (m in re.findAll(text)) {
            val v = evaluate(m.groupValues[1].trim())
            if (v != null) return v
        }
        return null
    }

    private fun evaluate(expr: String): Double? = try {
        expr.split('*').map { it.trim().replace("_", "").trimEnd('L', 'l', 'f', 'F').toDouble() }.fold(1.0) { a, b -> a * b }
    } catch (_: NumberFormatException) { null }

    @Test
    fun theTableIsNotEmpty() {
        assertTrue("constants table rows: ${rows.size}", rows.size >= 60)
    }

    @Test
    fun everyListedConstantMatchesTheCode() {
        val problems = mutableListOf<String>()
        for (r in rows) {
            val f = File(root, r.file)
            if (!f.exists()) { problems += "${r.constant}: no file ${r.file}"; continue }
            val actual = valueIn(f.readText(), nameOf(r.constant))
            val documented = r.value.toDoubleOrNull()
            when {
                actual == null -> problems += "${r.constant}: not found in ${r.file}"
                documented == null -> problems += "${r.constant}: value '${r.value}' is not a number"
                actual != documented -> problems += "${r.constant}: page says ${r.value}, code says ${actual}"
            }
        }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    @Test
    fun noConstantIsListedTwice() {
        val names = rows.map { it.constant }
        assertEquals(names.distinct().size, names.size)
    }

    @Test
    fun theEndPhraseListOnThePageIsTheOneInTheCode() {
        for (p in EndPhrases.PHRASES) assertTrue("missing end phrase: $p", page.contains("`$p`"))
        for (p in EndPhrases.IN_FLOWS) assertTrue("missing flow end phrase: $p", page.contains("`$p`"))
    }

    @Test
    fun theParserReadsTheShapesTheTableUses() {
        assertEquals(3.0, valueIn("companion object { const val LIMIT = 3 }", "LIMIT")!!, 0.0)
        assertEquals(3_600_000.0, valueIn("private const val STALE_MS = 60 * 60_000L", "STALE_MS")!!, 0.0)
        assertEquals(20.0, valueIn("    idle_reap_minutes: int = 20", "idle_reap_minutes")!!, 0.0)
        assertEquals(0.5, valueIn("const val UNSURE_BELOW = 0.5f", "UNSURE_BELOW")!!, 0.0)
        assertEquals(null, valueIn("val X = foo()", "X"))
    }

    @Test
    fun noEmDashesOnThePage() {
        assertFalse(page.contains('—'))
        assertFalse(page.contains('–'))
    }
}
