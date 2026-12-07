package app.wakelark.location

import app.wakelark.parking.ParkingCommand

/**
 * "Ask first": before a request that needs the phone's location goes out, the phone asks aloud.
 * Yes sends the request with the fix, this once. No asks for a place instead, and the answer
 * ("six two seven zero one", "Austin, Texas") is added to the request. Anything else is a new
 * request. One question is open at a time, and it lapses after [LAPSE_MS]. Pure; the service speaks.
 */
class LocationAsk {
    sealed class Step {
        /** Not an answer to anything open: carry on as a new request. */
        object NotMine : Step()
        /** Say [line] and wait for the answer. */
        data class Ask(val line: String) : Step()
        /** Say [line] and stop. */
        data class End(val line: String) : Step()
        /** Send [text]; [consent]: the fix may ride with it. */
        data class Send(val text: String, val consent: Boolean) : Step()
    }

    private enum class Phase { IDLE, CONSENT, PLACE }
    private var phase = Phase.IDLE
    private var original = ""
    private var askedAtMs = 0L
    private var consentedText: String? = null

    fun reset() { phase = Phase.IDLE; original = ""; consentedText = null }

    /** Opens the consent question for [text] and returns it to speak. Call only when the plan is [LocationResolver.Plan.AskFirst]; whether to ask is decided there. */
    fun ask(text: String, nowMs: Long): Step.Ask {
        phase = Phase.CONSENT; original = text; askedAtMs = nowMs
        return Step.Ask(CONSENT_LINE)
    }

    /** True while [text] is the request the user just said yes to (it must not be asked about again). */
    fun hasConsent(text: String): Boolean = consentedText == text

    /** True once for the request the user said yes to: its headers may carry the fix. */
    fun takeConsent(text: String): Boolean {
        val c = consentedText ?: return false
        consentedText = null
        return c == text
    }

    fun answer(said: String, nowMs: Long): Step {
        if (phase == Phase.IDLE || nowMs - askedAtMs > LAPSE_MS) { phase = Phase.IDLE; return Step.NotMine }
        val low = said.trim().lowercase().trimEnd('.', '!', '?')
        when (phase) {
            Phase.CONSENT -> {
                if (ParkingCommand.isYes(said)) { phase = Phase.IDLE; consentedText = original; return Step.Send(original, true) }
                if (ParkingCommand.isNo(said)) { phase = Phase.PLACE; askedAtMs = nowMs; return Step.Ask(PLACE_LINE) }
                phase = Phase.IDLE
                return Step.NotMine
            }
            Phase.PLACE -> {
                phase = Phase.IDLE
                if (CANCEL.matches(low)) return Step.End("Okay.")
                val place = placeFrom(low) ?: return Step.NotMine
                return Step.Send("$original in $place", false)
            }
            Phase.IDLE -> return Step.NotMine
        }
    }

    companion object {
        const val LAPSE_MS = 45_000L
        const val CONSENT_LINE = "Can I use your location for that? Say yes or no."
        const val PLACE_LINE = "Okay. Which place? Say a zip code, or a city and state."
        private val CANCEL = Regex("(?:never ?mind|forget it|cancel|skip it|no thanks|stop)")
        private val DIGITS = mapOf("zero" to "0", "oh" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4",
            "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9")

        /** A zip code (digits or spoken digits) or a short city and state; null for anything longer or odd. */
        fun placeFrom(low: String): String? {
            val words = low.replace(Regex("^(?:it'?s|its|in|for|at|try|how about|um|uh)\\s+"), "").trim().split(Regex("[ ,]+")).filter { it.isNotEmpty() }
            if (words.isEmpty() || words.size > 6) return null
            if (words.all { it in DIGITS } && words.size == 5) return words.joinToString("") { DIGITS.getValue(it) }
            if (words.size == 1 && words[0].matches(Regex("\\d{5}"))) return words[0]
            if (words.any { w -> !w.matches(Regex("[a-z.'\\-]+")) }) return null
            return words.joinToString(" ").replace(Regex("\\s+"), " ").let { raw ->
                // "austin texas" reads back fine for the assistant; keep the user's words, capitalised.
                raw.split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            }
        }
    }
}
