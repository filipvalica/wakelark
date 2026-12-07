package app.wakelark.parking

/**
 * Which location sources [ParkingManager.fix] tries, in order, and how long it waits for each.
 * The first version used GPS whenever it was on and nothing else: in a
 * car park, the place this is used most, the user waited 20 seconds in silence and then heard
 * "couldn't get a fix". Now the platform's fused provider (Android 12 and later, no Play
 * Services needed) goes first, GPS next on older phones, then the network provider for a few
 * seconds, and finally a recent last-known fix. Pure, so the order is tested.
 */
object FixPlan {
    data class Step(val provider: String, val timeoutMs: Long)

    const val GPS = "gps"
    const val NETWORK = "network"
    const val FUSED = "fused"
    /** How long the network provider gets after the first source has timed out. */
    const val NETWORK_TIMEOUT_MS = 5_000L
    /** A last-known fix older than this is not "where I am now"; a few minutes covers walking from the car. */
    const val LAST_KNOWN_MAX_AGE_MS = 3 * 60_000L

    /** [enabled]: the providers that are on right now. */
    fun steps(enabled: Set<String>, sdk: Int, primaryTimeoutMs: Long): List<Step> {
        val out = mutableListOf<Step>()
        val primary = when {
            sdk >= 31 && FUSED in enabled -> FUSED
            GPS in enabled -> GPS
            NETWORK in enabled -> NETWORK
            else -> enabled.firstOrNull { it != "passive" }
        } ?: return emptyList()
        out += Step(primary, primaryTimeoutMs)
        if (primary != NETWORK && NETWORK in enabled) out += Step(NETWORK, NETWORK_TIMEOUT_MS)
        return out
    }

    /** A last-known fix is accepted when it is recent; a fix of any accuracy is fine, it is reported as it is. */
    fun lastKnownUsable(ageMs: Long): Boolean = ageMs in 0..LAST_KNOWN_MAX_AGE_MS

    /** The fix's own accuracy, or null when the provider gave none: nothing is invented (0 would read as "within 5 meters"). */
    fun accuracyOrNull(hasAccuracy: Boolean, accuracy: Float): Float? = accuracy.takeIf { hasAccuracy && it > 0f }
}
