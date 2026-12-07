package app.wakelark.parking

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The Android side of [ParkingCommand]: one fresh location fix with a timeout, the compass
 * heading if the phone has one, and the saved spot in Settings storage. No Play Services: the
 * app has no other use for them, and the platform location manager gives a GPS fix outdoors,
 * which is where a car is. Indoors the fallbacks in [FixPlan] take over.
 */
object ParkingManager {
    private const val TAG = "Parking"
    /** Long enough for a cold GPS start under open sky on most phones; a car park roof may not get one. */
    const val FIX_TIMEOUT_MS = 20_000L
    /** A last-known fix this recent and this good is as good as a new one, and instant. */
    private const val RECENT_FIX_MS = 30_000L
    private const val RECENT_FIX_ACCURACY_M = 25f
    private const val HEADING_TIMEOUT_MS = 600L

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun load(s: SettingsManager): ParkingSpot? = ParkingSpot.decode(s.getParkingSpot())
    fun save(s: SettingsManager, spot: ParkingSpot) = s.setParkingSpot(spot.encode())
    fun clear(s: SettingsManager) = s.setParkingSpot(null)

    /** Location switched off for the whole phone, in quick settings. */
    fun locationOff(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return true
        return !LocationManagerCompat.isLocationEnabled(lm)
    }

    /**
     * Where the phone is: [lat], [lon], the fix's own [accuracyM] (null when the provider gave
     * none) and how old it was when it was taken ([ageMs], 0 for a fresh one).
     */
    data class Fix(val lat: Double, val lon: Double, val accuracyM: Float?, val ageMs: Long = 0L)

    /**
     * A fix, or null when every source failed. Tries [FixPlan.steps] in order (fused on Android
     * 12+, else GPS, then the network provider), after taking a last-known fix that is already
     * recent and good (the user is waiting). When all of them time out, a last-known fix from
     * the last few minutes is returned with its age, so the caller can say how old it is.
     */
    @Suppress("MissingPermission")
    suspend fun fix(context: Context, timeoutMs: Long = FIX_TIMEOUT_MS): Fix? {
        if (!hasPermission(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val enabled = lm.getProviders(true).toSet()
        val lastKnown = try {
            enabled.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.elapsedRealtimeNanos }
        } catch (_: SecurityException) { return null }
        fun ageOf(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L
        fun toFix(l: Location, ageMs: Long) = Fix(l.latitude, l.longitude, FixPlan.accuracyOrNull(l.hasAccuracy(), l.accuracy), ageMs)
        lastKnown?.let { last ->
            if (ageOf(last) in 0..RECENT_FIX_MS && last.hasAccuracy() && last.accuracy <= RECENT_FIX_ACCURACY_M) return toFix(last, 0L)
        }
        // The sources are asked together, so the network fix is already in hand when the primary one times out; the primary one still wins when it answers.
        val found = coroutineScope {
            val asked = FixPlan.steps(enabled, Build.VERSION.SDK_INT, timeoutMs).map { it to async { current(context, lm, it) } }
            var hit: Pair<FixPlan.Step, Location>? = null
            for ((step, job) in asked) {
                val loc = job.await()
                if (loc != null) { hit = step to loc; break }
                AppLogger.i(TAG, "no ${step.provider} fix in ${step.timeoutMs}ms")
            }
            asked.forEach { it.second.cancel() }
            hit
        }
        if (found != null) {
            AppLogger.i(TAG, "${found.first.provider} fix, accuracy ${found.second.accuracy.toInt()} m")
            return toFix(found.second, 0L)
        }
        lastKnown?.let { last ->
            val age = ageOf(last)
            if (FixPlan.lastKnownUsable(age)) {
                AppLogger.i(TAG, "using a last-known fix, ${age / 1000} s old")
                return toFix(last, age)
            }
        }
        return null
    }

    @Suppress("MissingPermission")
    internal suspend fun current(context: Context, lm: LocationManager, step: FixPlan.Step): Location? {
        val signal = CancellationSignal()
        val got = withTimeoutOrNull(step.timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                cont.invokeOnCancellation { signal.cancel() }
                try {
                    LocationManagerCompat.getCurrentLocation(lm, step.provider, signal, ContextCompat.getMainExecutor(context)) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                } catch (e: Exception) {
                    // SecurityException (refused) or IllegalArgumentException (a provider that went away).
                    AppLogger.w(TAG, "location request failed: ${e.javaClass.simpleName}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        if (got == null) signal.cancel()
        return got
    }

    /** Which way the phone faces, 0..360 from north, or null when there is no compass or it is slow. */
    suspend fun heading(context: Context): Float? {
        val sm = context.getSystemService(SensorManager::class.java) ?: return null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return null
        return withTimeoutOrNull(HEADING_TIMEOUT_MS) {
            suspendCancellableCoroutine<Float?> { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) {
                        val r = FloatArray(9)
                        val o = FloatArray(3)
                        SensorManager.getRotationMatrixFromVector(r, e.values)
                        SensorManager.getOrientation(r, o)
                        sm.unregisterListener(this)
                        if (cont.isActive) cont.resume(((Math.toDegrees(o[0].toDouble()) + 360.0) % 360.0).toFloat())
                    }
                    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
                }
                cont.invokeOnCancellation { sm.unregisterListener(listener) }
                sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }
}
