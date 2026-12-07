package app.wakelark.navigation

/**
 * When the app may open Maps itself and when it must also post a notification (2026-10-29
 * review). Pure, so the Android 15 rule is tested instead of remembered.
 *
 * Android 10 and later stop a background app from opening a screen, and the refusal is silent.
 * The "draw over other apps" permission was an exemption, but from Android 15 (SDK 35) it only
 * counts while an overlay window is actually visible, which a voice service does not have: the
 * start would be refused, [MapsLauncher.start] would report success, and nothing would open.
 */
object MapsPolicy {
    private const val Q = 29
    const val SDK_15 = 35

    /** The app is allowed to start a screen right now. */
    fun canOpen(sdk: Int, canDrawOverlays: Boolean, foreground: Boolean, a11yBound: Boolean = false): Boolean = when {
        sdk < Q -> true
        foreground -> true
        // A bound accessibility service exempts the app from the background start limit, on 15 as well.
        a11yBound -> true
        sdk >= SDK_15 -> false
        else -> canDrawOverlays
    }

    /**
     * The notification goes up whenever the app is not truly on screen, as well as the start
     * attempt and not instead of it: an attempt that is allowed by the overlay exemption on
     * Android 10 to 14 can still be refused by a phone maker's own background rules.
     */
    fun alsoNotify(sdk: Int, foreground: Boolean): Boolean = sdk >= Q && !foreground
}
