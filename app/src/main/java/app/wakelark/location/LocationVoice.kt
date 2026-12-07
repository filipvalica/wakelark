package app.wakelark.location

import android.content.Context
import android.os.Build
import app.wakelark.R
import app.wakelark.parking.ParkingManager
import app.wakelark.settings.SettingsManager
import app.wakelark.setup.JustInTime
import app.wakelark.setup.PermissionAsk

/**
 * The spoken location lines: why a fix cannot be tried (permission or location off), what to say
 * when none came, and whether "nearest X" goes to the assistant instead of a Maps search.
 */
class LocationVoice(
    private val context: Context,
    private val settings: () -> SettingsManager,
    private val permissions: PermissionAsk,
    /** The service holds the location foreground type (lost after a restart until the app is opened). */
    private val hasLocationType: () -> Boolean,
) {

    /** The spoken refusal when location is not allowed or is off, or null when a fix can be tried. */
    fun locationProblem(): String? = when {
        !ParkingManager.hasPermission(context) -> permissions.askPermissionNow(JustInTime.Feature.LOCATION)
        ParkingManager.locationOff(context) -> "Location is off on this phone. Turn it on in quick settings, then say it again."
        else -> null
    }

    /** No fix while the service lacks the location type: the same Android rule as the camera after a restart. */
    fun noFixLine(): String = if (!hasLocationType() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        "I couldn't get your location. Try again when you stop."
        else "I couldn't get a location fix. Under a roof or between tall buildings GPS may not reach; try again in the open."
    /** The chat's longer version of [noFixLine] (the spoken one does not send a driver to the screen, END-8). */
    fun noFixShown(): String = if (!hasLocationType() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        "I couldn't get your location. It only works after the app has been opened once since the phone restarted. Open ${context.getString(R.string.app_name)}, then try again."
        else noFixLine()

    /** "Nearest X" goes to the assistant instead of a Maps search on the phone (location/LocationResolver). */
    fun nearbyGoesToAssistant(text: String): Boolean = LocationResolver.assistantHandlesNearby(
        settings().getLocationMode(), text, settings().getFixedPlace(), LocationSharer.hasFreshFix(settings()))
}
