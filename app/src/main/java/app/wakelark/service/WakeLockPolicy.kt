package app.wakelark.service

/**
 * The partial wake lock that keeps the wake listener alive on battery. It used to be taken once
 * with a 10 hour cap and never renewed, so a phone left armed for a long day lost the lock in the afternoon.
 * Now it is taken for [LEASE_MS] and renewed every [RENEW_MS] while the app is armed and not on a charger
 * (a charger keeps the phone awake anyway, and the app releases the lock then, as before). Pure.
 */
object WakeLockPolicy {
    const val LEASE_MS = 2 * 60 * 60 * 1000L
    const val RENEW_MS = 60 * 60 * 1000L

    enum class Action { RENEW, RELEASE, NONE }

    /** What the hourly look should do. [armed]: voice mode on and the service running. */
    fun onTick(armed: Boolean, charging: Boolean, held: Boolean): Action = when {
        charging -> if (held) Action.RELEASE else Action.NONE
        armed -> Action.RENEW
        else -> Action.NONE
    }

    fun logLine(action: Action, charging: Boolean) = when (action) {
        Action.RENEW -> "WakeLock renewed (armed, on battery, lease ${LEASE_MS / 3_600_000L} h)"
        Action.RELEASE -> "WakeLock released (charger connected)"
        Action.NONE -> "WakeLock unchanged (${if (charging) "charging" else "not armed"})"
    }
}
