package app.wakelark.tts

/**
 * Turns the written forms a reply is full of (times, dates, decimals, ranges, money,
 * temperatures) into words a speech engine reads the way a person would say them. Runs at the
 * top of [ttsSanitizeText], before the generic punctuation rules, because those rules turn
 * ":" into a space ("18:44" became "18 44", heard as "1800 44"), "/" into a space ("10/29"
 * became "10 29"), "." between digits into a space ("2.5" became "2 5"), and delete the degree
 * sign and the dollar sign's position ("$5" became "dollar 5").
 *
 * Pure Kotlin, no Android types: the 12 or 24 hour choice comes in as a flag, resolved by the
 * caller from the phone's setting (settings/SpeechPrefs).
 */
object SpeechNormalizer {

    fun normalize(input: String, use24h: Boolean = false): String {
        if (input.isBlank()) return input
        var t = input
        t = t.replace('’', '\'')
        t = meridiem(t)
        t = timeRanges(t, use24h)
        t = bareHours(t, use24h)
        t = money(t)
        t = degrees(t)
        t = dates(t)
        t = ranges(t)
        t = decimals(t)
        return t
    }

    // -- times --------------------------------------------------------------

    /**
     * "p.m." and "a.m." after a number become "PM" and "AM". With the dots the engine reads each
     * letter as its own sentence, heard as "paws" or "pause". A final dot that ends the sentence
     * (end of text, or a capital letter next) is kept; one inside the sentence is dropped so it
     * does not add a pause.
     */
    private val MERIDIEM_RE = Regex("(\\d)\\s?([ap])\\.?\\s?m(\\.?)(?![a-z])", RegexOption.IGNORE_CASE)
    private val SENTENCE_NEXT = Regex("^\\s*(?:$|[A-Z\"'(])")

    private fun meridiem(text: String): String =
        MERIDIEM_RE.replace(text) { m ->
            val tag = m.groupValues[2].uppercase() + "M"
            val dot = m.groupValues[3].isNotEmpty() && SENTENCE_NEXT.containsMatchIn(text.substring(m.range.last + 1))
            "${m.groupValues[1]} $tag" + if (dot) "." else ""
        }

    /** A bare hour with am or pm ("1 PM", "3 AM"), after [meridiem]: same words as "1:00 PM". */
    private val BARE_HOUR_RE = Regex("(?<![\\d:.])(?<!\\d )(\\d{1,2}) ([AP])M\\b")

    private fun bareHours(text: String, use24h: Boolean): String =
        BARE_HOUR_RE.replace(text) { m ->
            time(m.groupValues[1], "00", m.groupValues[2], use24h) ?: m.value
        }


    private const val TIME = "(?<![\\d:.])(\\d{1,2}):([0-5]\\d)(?![\\d]|:\\d)(?:\\s?([ap])\\.?m\\b)?"
    private val TIME_RE = Regex("$TIME(?:\\s?[-–—]\\s?(\\d{1,2}):([0-5]\\d)(?![\\d]|:\\d)(?:\\s?([ap])\\.?m\\b)?)?", RegexOption.IGNORE_CASE)

    private fun timeRanges(text: String, use24h: Boolean): String =
        TIME_RE.replace(text) { m ->
            val g = m.groupValues
            val first = time(g[1], g[2], g[3], use24h) ?: return@replace m.value
            if (g[4].isEmpty()) return@replace first
            val second = time(g[4], g[5], g[6], use24h) ?: return@replace m.value
            "$first to $second"
        }

    /**
     * One clock time as words, or null when the digits are not a time of day (hour over 23, or
     * over 12 with an am or pm). 12 hour output is "6 44 PM" or "6 PM": the engine reads the
     * digits as "six forty-four" and never sees a colon. 24 hour output is spelled out
     * ("eighteen forty-four", "eighteen hundred", "zero zero zero five").
     *
     * A plain "1:30" with no am or pm and an hour of 1 to 12 is ambiguous (a duration, a score);
     * in 12 hour mode it only loses its colon.
     */
    internal fun time(hourS: String, minS: String, ampm: String, use24h: Boolean): String? {
        val hour = hourS.toIntOrNull() ?: return null
        val min = minS.toIntOrNull() ?: return null
        val suffix = ampm.lowercase()
        if (hour > 23) return null
        if (suffix.isNotEmpty() && hour !in 0..12) {
            // "18:30 PM": the hour is already a 24 hour one.
            return clock(hour, min, "", use24h, forced = true)
        }
        val h24 = when {
            suffix == "p" && hour < 12 -> hour + 12
            suffix == "a" && hour == 12 -> 0
            else -> hour
        }
        val unambiguous = suffix.isNotEmpty() || hour >= 13 || hour == 0 || hourS.length == 2 && hourS.startsWith("0")
        return clock(h24, min, suffix, use24h, forced = unambiguous)
    }

    private fun clock(h24: Int, min: Int, suffix: String, use24h: Boolean, forced: Boolean): String {
        if (use24h) {
            if (h24 == 0 && min == 0) return "zero hundred"
            val hourWords = when {
                h24 == 0 -> "zero zero"
                h24 < 10 -> if (forced) "zero ${NUMBER[h24]}" else NUMBER[h24]
                else -> words(h24)
            }
            val minWords = when {
                min == 0 -> if (!forced && h24 in 1..9) "" else "hundred"
                min < 10 -> "zero ${NUMBER[min]}"
                else -> words(min)
            }
            return "$hourWords $minWords".trim()
        }
        if (!forced) return if (min == 0) "$h24" else "$h24 ${two(min)}"
        val h12 = if (h24 % 12 == 0) 12 else h24 % 12
        val tag = if (h24 < 12) "AM" else "PM"
        return if (min == 0) "$h12 $tag" else "$h12 ${two(min)} $tag"
    }

    /** "05" for 5: said "oh five" by the engine when it reads "6 05 PM". */
    private fun two(n: Int) = if (n < 10) "0$n" else "$n"

    private val NUMBER = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty")

    internal fun words(n: Int): String = when {
        n < 20 -> NUMBER[n]
        n % 10 == 0 -> TENS[n / 10]
        else -> "${TENS[n / 10]}-${NUMBER[n % 10]}"
    }

    // -- money --------------------------------------------------------------

    private val MONEY_RE = Regex("\\$(\\d[\\d,]*)(?:\\.(\\d{1,2}))?(?!\\d)(\\s?(?:thousand|million|billion|trillion)\\b)?", RegexOption.IGNORE_CASE)

    private fun money(text: String): String =
        MONEY_RE.replace(text) { m ->
            val whole = m.groupValues[1].trimEnd(',')
            val cents = m.groupValues[2]
            val scale = m.groupValues[3].trim()
            when {
                scale.isNotEmpty() -> "$whole${if (cents.isNotEmpty()) ".$cents" else ""} $scale dollars"
                cents.isEmpty() || cents.toInt() == 0 -> "$whole ${if (whole == "1") "dollar" else "dollars"}"
                whole == "0" -> "${cents.padEnd(2, '0').toInt()} cents"
                else -> "$whole ${if (whole == "1") "dollar" else "dollars"} and ${cents.padEnd(2, '0').toInt()} cents"
            }
        }

    // -- temperatures -------------------------------------------------------

    private val DEGREES_RE = Regex("(?:(?<![\\w.])([-−]))?(\\d+(?:\\.\\d+)?)\\s?[°º˚]\\s?([FfCc])?(?![A-Za-z])")

    private fun degrees(text: String): String =
        DEGREES_RE.replace(text) { m ->
            val minus = if (m.groupValues[1].isNotEmpty()) "minus " else ""
            val unit = when (m.groupValues[3].lowercase()) {
                "f" -> " Fahrenheit"
                "c" -> " Celsius"
                else -> ""
            }
            "$minus${m.groupValues[2]} degrees$unit"
        }

    // -- dates and fractions ------------------------------------------------

    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )
    private val FRACTIONS = mapOf(
        "1/2" to "one half", "1/3" to "one third", "2/3" to "two thirds", "1/4" to "one quarter",
        "3/4" to "three quarters", "1/8" to "one eighth", "3/8" to "three eighths", "5/8" to "five eighths", "7/8" to "seven eighths",
    )
    private val DATE_RE = Regex("(?<![\\w/.])(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d{2}))?(?![\\w/]|\\.\\d)")

    private fun dates(text: String): String =
        DATE_RE.replace(text) { m ->
            val month = m.groupValues[1].toInt()
            val day = m.groupValues[2].toInt()
            val year = m.groupValues[3]
            if (year.isEmpty()) {
                FRACTIONS["$month/$day"]?.let { return@replace it }
            }
            if (month !in 1..12 || day !in 1..31) return@replace m.value
            val y = when (year.length) { 0 -> ""; 2 -> " 20$year"; else -> " $year" }
            "${MONTHS[month - 1]} $day$y"
        }

    // -- ranges and decimals ------------------------------------------------

    private val RANGE_RE = Regex("(?<![\\w.−-])(\\d{1,3}(?:\\.\\d+)?)\\s?[-–]\\s?(\\d{1,3}(?:\\.\\d+)?)(?![\\w-]|\\.\\d)")

    private fun ranges(text: String): String = RANGE_RE.replace(text) { "${it.groupValues[1]} to ${it.groupValues[2]}" }

    private val DECIMAL_RE = Regex("(?<![\\w.])(\\d+)\\.(\\d+)(?![\\w]|\\.\\d)")

    /** "2.5" is "2 point 5"; "3.14" is "3 point 1 4": digits after the point are said one by one. */
    private fun decimals(text: String): String = DECIMAL_RE.replace(text) { m ->
        val frac = m.groupValues[2]
        "${m.groupValues[1]} point ${frac.toCharArray().joinToString(" ")}"
    }
}
