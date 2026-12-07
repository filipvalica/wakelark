package app.wakelark.location

/**
 * The one decision behind every lookup that needs a place (weather, "nearest X", whatever comes
 * next): given the setting, the user's words and the fixed place, what does this request carry?
 * Order: a place spoken in the request beats the setting; the setting supplies the default; with
 * no access and no spoken place the answer is to ask for one. Pure, so each mode is table-tested.
 */
object LocationResolver {
    sealed class Plan {
        /** Not about a place, or nothing to attach. */
        object Nothing : Plan()
        /** The user named the place: no position is attached; the assistant looks that place up. */
        data class Spoken(val place: String) : Plan()
        /** Attach the phone's own fix, if it has a fresh one. */
        object Device : Plan()
        /** Ask aloud first; a yes then means [Device] for this request only. */
        object AskFirst : Plan()
        /** Attach the fixed place. */
        data class Fixed(val place: FixedPlace) : Plan()
        /** Nothing may be attached and no place was given: the assistant asks which place. */
        object NeedPlace : Plan()
    }

    fun plan(mode: LocationMode, text: String, fixed: FixedPlace?): Plan {
        val needs = SpokenPlace.needsLocation(text)
        if (!needs) return if (mode == LocationMode.FIXED && fixed != null) Plan.Fixed(fixed) else Plan.Nothing
        val spoken = SpokenPlace.extract(text)
        if (spoken == SpokenPlace.HOME) return if (fixed != null) Plan.Fixed(fixed) else Plan.NeedPlace
        if (spoken != null) return Plan.Spoken(spoken)
        return when (mode) {
            LocationMode.SEND -> Plan.Device
            LocationMode.ASK -> Plan.AskFirst
            LocationMode.NONE -> Plan.NeedPlace
            LocationMode.FIXED -> fixed?.let { Plan.Fixed(it) } ?: Plan.NeedPlace
        }
    }

    const val MODE_HEADER = "x-location-mode"
    const val SOURCE_HEADER = "x-location-source"
    const val LABEL_HEADER = "x-location-label"

    /**
     * The request headers for [plan]. [deviceHeader]: the `x-location` value of a fresh fix, or null.
     * [consent]: the user said yes to this very request (ask first). The mode is always named so the
     * server can tell "no access" from an older app; the position only when the plan allows it.
     */
    fun headers(mode: LocationMode, plan: Plan, deviceHeader: String?, consent: Boolean): Map<String, String> {
        val h = linkedMapOf(MODE_HEADER to mode.id)
        when (plan) {
            Plan.Device -> deviceHeader?.let { h[LocationHeader.HEADER] = it }
            Plan.AskFirst -> if (consent) deviceHeader?.let { h[LocationHeader.HEADER] = it }
            is Plan.Fixed -> {
                h[LocationHeader.HEADER] = plan.place.coordinates
                h[SOURCE_HEADER] = "fixed"
                h[LABEL_HEADER] = java.net.URLEncoder.encode(plan.place.label, "UTF-8").replace("+", "%20")
            }
            else -> Unit
        }
        return h
    }

    /**
     * Whether "nearest X" belongs to the assistant (true) or is a Maps search on the phone (false).
     * No access keeps Maps on the phone, which asks the phone itself and tells nobody; any other
     * mode lets the assistant pick the place, with a fresh fix when it is the device's.
     */
    fun assistantHandlesNearby(mode: LocationMode, text: String, fixed: FixedPlace?, hasFreshFix: Boolean): Boolean =
        when (mode) {
            LocationMode.NONE -> false
            LocationMode.FIXED -> fixed != null
            LocationMode.ASK -> true
            LocationMode.SEND -> hasFreshFix || SpokenPlace.extract(text).let { it != null && it != SpokenPlace.HOME }
        }
}
