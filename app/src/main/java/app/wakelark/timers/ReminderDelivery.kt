package app.wakelark.timers

/**
 * Where a spoken reminder is kept: on this phone (the default, works offline) or by the
 * server, which runs the hook set in its .env (REMIND_HOOK) for people who want reminders to
 * arrive somewhere else. Stored as [stored]; anything unknown reads as [PHONE].
 *
 * Chosen under Settings > Assistant > "Reminders"; key `reminder_delivery` in SettingsManager.
 */
enum class ReminderDelivery(val stored: String) {
    PHONE("phone"), SERVER("server");

    companion object {
        fun fromStored(s: String?): ReminderDelivery = entries.firstOrNull { it.stored == s } ?: PHONE
    }
}
