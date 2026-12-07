package app.wakelark.parking

import app.wakelark.service.Conversation
import android.os.SystemClock
import androidx.lifecycle.LifecycleService
import app.wakelark.camera.VoicePhoto
import app.wakelark.location.LocationVoice
import app.wakelark.navigation.NavigationCommand
import app.wakelark.settings.SettingsManager
import app.wakelark.timers.TimerCommand
import app.wakelark.timers.TimerManager
import app.wakelark.util.AppLogger

/** Parking by voice: save the spot (with a photo if asked), find it, forget it, walk back to the car. */
class ParkingVoice(private val service: LifecycleService, private val location: LocationVoice, private val conv: Conversation, private val host: Host) {

    /** What the voice service lends: its settings, the turn's speech and history, and the held-work runner. */
    interface Host {
        val settings: SettingsManager
        val workGen: Int
        /** No message or call question is open (its yes would be theirs). */
        val flowsIdle: Boolean
        fun userLine(text: String)
        fun sayLocal(line: String, shown: String = line)
        fun speakLocal(text: String)
        fun appendUserMessage(text: String, images: List<String>)
        fun appendAssistantMessage(text: String)
        fun launchWork(fallback: String, block: suspend (gen: Int) -> Unit)
        fun addGrantedForegroundTypes()
        fun shutter()
        fun endConversation()
        fun navigateTo(destination: String, mode: NavigationCommand.Mode, label: String)
    }

    fun runParking(text: String, cmd: ParkingCommand) {
        AppLogger.i(TAG, "Parking command: $cmd")
        when (cmd) {
            is ParkingCommand.Save -> saveParking(text, cmd.withPhoto)
            ParkingCommand.Find -> { host.userLine(text); findParking() }
            ParkingCommand.Walk -> { host.userLine(text); walkToCar() }
            ParkingCommand.Forget -> {
                host.userLine(text)
                val had = ParkingManager.load(host.settings) != null
                ParkingManager.clear(host.settings)
                host.sayLocal(if (had) "Forgotten." else "No parking spot was saved.")
            }
            is ParkingCommand.Expires -> {
                // Through the timer list, so it shows, rings and cancels like any other timer.
                host.userLine(text)
                TimerManager.start(service, cmd.durationMs, ParkingCommand.TIMER_LABEL)
                host.sayLocal("Parking timer set for ${TimerCommand.spoken(cmd.durationMs)}.")
            }
        }
    }

    /** "Remember where I parked": one fresh fix, the heading if cheap, then the photo if asked for. */
    private fun saveParking(text: String, withPhoto: Boolean) {
        location.locationProblem()?.let { host.userLine(text); host.sayLocal(it); return }
        host.addGrantedForegroundTypes()
        host.launchWork("Something went wrong saving the spot. Say it again.") { gen ->
            val heading = ParkingManager.heading(service)
            val fix = ParkingManager.fix(service)
            if (gen != host.workGen) return@launchWork
            if (fix == null) {
                host.userLine(text)
                host.sayLocal(location.noFixLine(), location.noFixShown())
                return@launchWork
            }
            val now = System.currentTimeMillis()
            val spot = ParkingSpot(fix.lat, fix.lon, fix.accuracyM, now - fix.ageMs, heading)
            ParkingManager.save(host.settings, spot)
            val saved = ParkingSpot.savedLine(fix.accuracyM, fix.ageMs, ParkingSpot.usesFeet())
            if (!withPhoto) {
                host.userLine(text)
                host.sayLocal(saved)
                return@launchWork
            }
            if (!VoicePhoto.hasPermission(service)) {
                host.userLine(text)
                host.sayLocal("Saved where you parked. I don't have camera access, so there is no photo.")
                return@launchWork
            }
            VoicePhoto.take(service, service) { r ->
                // The camera answers later than the coroutine lives: a conversation that ended meanwhile is not spoken into.
                if (gen != host.workGen) return@take
                try {
                    if (r is VoicePhoto.Result.Saved) {
                        host.shutter()
                        ParkingManager.save(host.settings, spot.copy(photoUri = r.uri.toString()))
                        host.appendUserMessage(text, listOf(r.uri.toString()))
                        host.sayLocal("Saved where you parked, with a photo.")
                    } else {
                        host.userLine(text)
                        host.sayLocal("Saved where you parked, but I couldn't take the photo.")
                    }
                } catch (e: Exception) {
                    AppLogger.e(TAG, "parking photo follow-up failed", e)
                    host.sayLocal("Saved where you parked.")
                }
            }
        }
    }

    /** "Where did I park?": how far, which way and how long ago, then the offer of walking directions. */
    private fun findParking() {
        val spot = ParkingManager.load(host.settings)
            ?: return host.sayLocal("No parking spot is saved. Say \"remember where I parked\" when you leave the car.")
        val feet = ParkingSpot.usesFeet()
        val problem = location.locationProblem()
        if (problem != null) {
            // Say why there is no distance (permission or location off), then what is known and the offer.
            conv.parkingOfferAtMs = SystemClock.elapsedRealtime()
            host.sayLocal("$problem ${spot.parkedLine(System.currentTimeMillis())} Want walking directions?")
            return
        }
        host.launchWork("I couldn't work out where you are. Say it again.") { gen ->
            // Shorter than a save: the user is waiting to walk, and Maps can find them itself.
            val fix = ParkingManager.fix(service, timeoutMs = 10_000L)
            if (gen != host.workGen) return@launchWork
            val here = fix?.let { Triple(it.lat, it.lon, it.accuracyM) }
            val line = spot.describe(here, System.currentTimeMillis(), feet)
            val photo = if (spot.photoUri != null) " There is a photo of the spot in the gallery." else ""
            host.appendAssistantMessage("$line$photo Want walking directions?")
            conv.parkingOfferAtMs = SystemClock.elapsedRealtime()
            host.speakLocal("$line Want walking directions?")
        }
    }

    /** The answer to "Want walking directions?"; true when it was one. Anything else is a new request. */
    fun answerParkingOffer(text: String): Boolean {
        val at = conv.parkingOfferAtMs
        conv.parkingOfferAtMs = 0L
        if (at == 0L || SystemClock.elapsedRealtime() - at > PARKING_OFFER_MS) return false
        // A message announced after the offer ("Read it?") asked the newer question: its yes is the text's.
        if (!host.flowsIdle) return false
        return when {
            ParkingCommand.isYes(text) -> { host.userLine(text); walkToCar(); true }
            ParkingCommand.isNo(text) -> {
                host.userLine(text)
                host.appendAssistantMessage("Okay.")
                host.endConversation()
                true
            }
            else -> false
        }
    }

    private fun walkToCar() {
        val spot = ParkingManager.load(host.settings)
            ?: return host.sayLocal("No parking spot is saved. Say \"remember where I parked\" when you leave the car.")
        host.navigateTo("${spot.lat},${spot.lon}", NavigationCommand.Mode.WALK, "your car")
    }

    private companion object {
        const val TAG = "VoiceService"
        /** "Want walking directions?" is answered in the follow-up window or not at all. */
        const val PARKING_OFFER_MS = 30_000L
    }
}
