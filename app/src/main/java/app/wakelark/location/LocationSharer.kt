package app.wakelark.location

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import app.wakelark.parking.FixPlan
import app.wakelark.parking.ParkingManager
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps one cached fix fresh for the `x-location` header while the setting is on and voice
 * mode is armed. One balanced-power, single-shot fix a minute (fused on Android 12+, else the
 * network provider, else a recent last-known one): GPS is never held open. Off, or no
 * permission: nothing runs and the cache is cleared, so a later request cannot carry an old place.
 */
object LocationSharer {
    private const val TAG = "LocationSharer"
    private const val FIX_TIMEOUT_MS = 10_000L
    private const val IDLE_CHECK_MS = 15_000L
    private const val RECENT_FIX_MS = 30_000L

    @Volatile private var last: LocationHeader.Sample? = null

    /** The header value for this request, or null (setting off, no fix, fix too old). */
    fun headerValue(settings: SettingsManager): String? {
        if (!settings.isShareLocation()) return null
        return LocationHeader.format(last, SystemClock.elapsedRealtime())
    }

    /**
     * The location headers for the request whose words are [text]: the mode always, a position only when
     * [LocationResolver] allows it (device fix, or the fixed place). [consent]: the user just said yes to this request.
     */
    fun requestHeaders(settings: SettingsManager, text: String, consent: Boolean): Map<String, String> {
        val mode = settings.getLocationMode()
        val fixed = settings.getFixedPlace()
        val plan = LocationResolver.plan(mode, text, fixed)
        return LocationResolver.headers(mode, plan, headerValue(settings), consent)
    }

    /** True when the setting is on and a request right now would carry a header. */
    fun hasFreshFix(settings: SettingsManager): Boolean = headerValue(settings) != null

    fun clear() { last = null }

    fun start(context: Context, scope: CoroutineScope, settings: SettingsManager, armed: () -> Boolean) {
        scope.launch {
            while (isActive) {
                if (!settings.isShareLocation() || !ParkingManager.hasPermission(context)) {
                    last = null
                    delay(IDLE_CHECK_MS)
                    continue
                }
                if (armed()) {
                    try { refresh(context) } catch (e: Exception) { AppLogger.w(TAG, "refresh failed: ${e.javaClass.simpleName}") }
                    // Re-check the setting often even between fixes, so switching off drops the cache within seconds.
                    var waited = 0L
                    while (waited < LocationHeader.REFRESH_MS && settings.isShareLocation() && isActive) { delay(IDLE_CHECK_MS); waited += IDLE_CHECK_MS }
                } else {
                    delay(IDLE_CHECK_MS)
                }
            }
        }
    }

    private fun sample(l: Location): LocationHeader.Sample {
        val taken = SystemClock.elapsedRealtime() - (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L
        return LocationHeader.Sample(
            l.latitude, l.longitude, FixPlan.accuracyOrNull(l.hasAccuracy(), l.accuracy), taken,
            headingDeg = if (l.hasBearing() && l.hasSpeed() && l.speed > 1f) l.bearing else null,
            speedMps = if (l.hasSpeed()) l.speed else null,
        )
    }

    @Suppress("MissingPermission")
    private suspend fun refresh(context: Context) {
        if (ParkingManager.locationOff(context)) return
        val lm = context.getSystemService(LocationManager::class.java) ?: return
        val enabled = lm.getProviders(true).toSet()
        // GPS is never held open: with no fused or network provider only a last-known fix is used.
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && FixPlan.FUSED in enabled -> FixPlan.FUSED
            FixPlan.NETWORK in enabled -> FixPlan.NETWORK
            else -> null
        }
        val lastKnown = try {
            enabled.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.elapsedRealtimeNanos }
        } catch (_: SecurityException) { null }
        // Another app's fix this young is as good as a new one.
        if (lastKnown != null && SystemClock.elapsedRealtimeNanos() - lastKnown.elapsedRealtimeNanos in 0..RECENT_FIX_MS * 1_000_000L) {
            last = sample(lastKnown)
            return
        }
        val got = provider?.let { ParkingManager.current(context, lm, FixPlan.Step(it, FIX_TIMEOUT_MS)) }
        val fix = got ?: lastKnown
        fix?.let { last = sample(it) } ?: AppLogger.d(TAG, "no fix this round")
    }
}
