package app.wakelark.util

/**
 * Human-readable build label, bumped by hand on every APK pushed for testing. Logged
 * at startup and shown as a toast so the build actually running on the phone is never
 * a guess (a phone can keep installing a stale cached APK).
 */
object BuildInfo {
    const val LABEL = "v0.85"  // Build label shown in the app and sent as x-app-version; bumped by hand for each APK.
}
