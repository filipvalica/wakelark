package app.wakelark.screenshot

/**
 * Whether the screenshot service is switched on in Android's accessibility settings, and the
 * words the phone says when it is not. Pure, for tests; [ScreenshotService] does the Android side.
 */
object ScreenAccess {
    /**
     * [enabledServices] is Settings.Secure "enabled_accessibility_services": component names
     * separated by colons, each either "pkg/full.Class" or "pkg/.Class".
     */
    fun isListed(enabledServices: String?, packageName: String, className: String): Boolean {
        if (enabledServices.isNullOrBlank()) return false
        val short = className.removePrefix(packageName)
        return enabledServices.split(':').map { it.trim() }.any { e ->
            val (p, c) = e.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            p == packageName && (c == className || c == short)
        }
    }

    /** Said once; afterwards the shorter line, so a repeat does not read the same sentence again. */
    fun notAllowedLine(appName: String, alreadyTold: Boolean): String =
        if (alreadyTold) "Screen access is still off." else "I need screen access first. Open $appName settings, Permissions."

    /**
     * The accessibility list with [component] added once ("pkg/full.Class"), for putting screen access back
     * after an update switched it off (2026-11-05 v55 and 2026-11-06 v57 installs both dropped it).
     */
    fun withService(enabledServices: String?, component: String): String {
        val parts = (enabledServices ?: "").split(':').map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.any { it == component }) parts.joinToString(":") else (parts + component).joinToString(":")
    }

    const val NO_SERVER = "The server address is not set."

    /**
     * Why a screenshot must not be taken: it could not be sent. The server address is required;
     * the API token is optional in this app, so it is not checked. Never a screenshot that is
     * not sent.
     */
    fun sendBlocker(serverUrl: String): String? = if (serverUrl.isBlank()) NO_SERVER else null

    /** The capture gets this long to answer before the turn ends with [FAILED]. */
    const val CAPTURE_TIMEOUT_MS = 5_000L

    const val FAILED = "I couldn't take the screenshot."
    const val UNSUPPORTED = "This phone's Android version can't take screenshots for me."
    const val SECURE_SCREEN_NOTE = "That screen does not allow screenshots."
}
