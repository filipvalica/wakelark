package app.wakelark.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Source guard: the empty-state circle, the message box and the voice-mode pill take their tint from the accent overlay, readable in both modes. */
class AccentSurfacesTest {
    private fun res(path: String) = File("src/main/res/$path").readText()
    private val accents = listOf("Blue", "Green", "Purple", "Red", "Teal")
    private val attrs = listOf("accentSurface", "accentInputSurface", "accentPillSurface")

    private fun overlay(xml: String, name: String): String =
        Regex("""<style name="Theme\.Wakelark\.Overlay\.$name"[^>]*>(.*?)</style>""", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: ""

    private fun hex(s: String): Int = s.removePrefix("#").toLong(16).toInt()
    private fun lum(c: Int): Double {
        fun f(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
        return 0.2126 * f((c shr 16) and 255) + 0.7152 * f((c shr 8) and 255) + 0.0722 * f(c and 255)
    }
    private fun contrast(a: Int, b: Int): Double { val (x, y) = lum(a).let { l -> lum(b).let { m -> maxOf(l, m) to minOf(l, m) } }; return (x + 0.05) / (y + 0.05) }
    private fun color(xml: String, name: String) = hex(Regex("""<color name="$name">(#[0-9A-Fa-f]{6})</color>""").find(xml)!!.groupValues[1])

    @Test fun surfacesPointAtTheAccentAttributes() {
        assertTrue(res("drawable/bg_empty_state_icon.xml").contains("?attr/accentSurface"))
        assertTrue(res("drawable/bg_input_group.xml").contains("?attr/accentInputSurface"))
        assertTrue(res("drawable/bg_voice_mode_on.xml").contains("?attr/accentPillSurface"))
    }

    @Test fun everyAccentOverlayTintsAllThreeAndNightHasItsOwnInputAndPill() {
        for (a in accents) for (attr in attrs) assertTrue("$a $attr", overlay(res("values/themes.xml"), a).contains("""name="$attr""""))
        val night = res("values-night/colors.xml")
        for (a in accents) for (c in listOf("input", "pill")) assertTrue("night $a $c", night.contains("""name="accent_${a.lowercase()}_$c""""))
    }

    @Test fun baseThemesKeepTodaysPeachForTheDefaultAccent() {
        for (f in listOf("values/themes.xml", "values-night/themes.xml")) {
            val t = res(f)
            assertTrue(f, t.contains("""name="accentSurface">@color/surface_variant_light""") && t.contains("""name="accentInputSurface">@color/input_group_surface""") &&
                t.contains("""name="accentPillSurface">@color/voice_idle_bg"""))
        }
    }

    @Test fun textStaysReadableOnTheTintedSurfaces() {
        val day = res("values/colors.xml"); val night = res("values-night/colors.xml")
        val fg = mapOf(
            "values" to mapOf("accentSurface" to color(day, "text_primary_light"), "accentInputSurface" to color(day, "text_primary_light"), "accentPillSurface" to color(day, "voice_idle_text")),
            "values-night" to mapOf("accentInputSurface" to color(day, "text_primary_dark"), "accentPillSurface" to color(night, "voice_idle_text")))
        for ((dir, text) in fg) for (a in accents) for ((attr, f) in text) {
            val ref = Regex("""name="$attr">@color/(\w+)""").find(overlay(res("values/themes.xml"), a))!!.groupValues[1]
            val bg = color(if (dir == "values") day else night, ref)
            assertTrue("$dir $a $attr ${contrast(f, bg)}", contrast(f, bg) >= 4.5)
        }
    }
}
