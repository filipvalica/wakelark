package app.wakelark.commands

import app.wakelark.alarms.AlarmCommand
import app.wakelark.calendar.CalendarCommand
import app.wakelark.calls.CallCommand
import app.wakelark.calls.CallFlow
import app.wakelark.calls.TextCommand
import app.wakelark.camera.CameraModeCommand
import app.wakelark.camera.PhotoCommand
import app.wakelark.flashlight.FlashlightCommand
import app.wakelark.media.MediaCommand
import app.wakelark.navigation.NavigationCommand
import app.wakelark.navigation.NearbyCommand
import app.wakelark.parking.ParkingCommand
import app.wakelark.play.OpenAppCommand
import app.wakelark.play.PlayCommand
import app.wakelark.screenshot.ScreenshotCommand
import app.wakelark.timers.ReminderCommand
import app.wakelark.timers.StopwatchCommand
import app.wakelark.timers.TimerCommand
import app.wakelark.volume.VolumeCommand
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Which phone command claims an utterance, in VoiceService's order, honouring the switches.
 * Only the commands whose parsers need no conversation state are here; the call, text and
 * reply flows are switched where they start (CallVoice.handleCallStep and VoiceService.flushUtterance),
 * so a switch never cuts into a "which one?" or a countdown already under way.
 */
sealed class CommandClaim(val command: PhoneCommand) {
    data class Camera(val cmd: CameraModeCommand) : CommandClaim(PhoneCommand.CAMERA_MODE)
    object Help : CommandClaim(PhoneCommand.HELP) { override fun toString() = "Help" }
    data class Parking(val cmd: ParkingCommand) : CommandClaim(PhoneCommand.PARKING)
    data class Navigate(val cmd: NavigationCommand) : CommandClaim(PhoneCommand.NAVIGATION)
    data class Nearby(val cmd: NearbyCommand) : CommandClaim(PhoneCommand.NEARBY)
    data class Stopwatch(val cmd: StopwatchCommand) : CommandClaim(PhoneCommand.STOPWATCH)
    data class Calendar(val cmd: CalendarCommand) : CommandClaim(PhoneCommand.CALENDAR)
    data class Photo(val cmd: PhotoCommand) : CommandClaim(PhoneCommand.PHOTO)
    data class Screenshot(val cmd: ScreenshotCommand) : CommandClaim(PhoneCommand.SCREENSHOT)
    data class Timer(val cmd: TimerCommand) : CommandClaim(PhoneCommand.TIMERS)
    data class Reminder(val cmd: ReminderCommand) : CommandClaim(PhoneCommand.REMINDERS)
    data class Play(val cmd: PlayCommand) : CommandClaim(PhoneCommand.MEDIA)
    data class OpenApp(val cmd: OpenAppCommand) : CommandClaim(PhoneCommand.OPEN_APP)
    data class Alarm(val cmd: AlarmCommand) : CommandClaim(PhoneCommand.ALARMS)
    data class Volume(val cmd: VolumeCommand) : CommandClaim(PhoneCommand.VOLUME)
    data class Flashlight(val cmd: FlashlightCommand) : CommandClaim(PhoneCommand.FLASHLIGHT)
    data class Media(val cmd: MediaCommand) : CommandClaim(if (cmd == MediaCommand.STOP_LISTENING) PhoneCommand.STOP else PhoneCommand.MEDIA)

    companion object {
        /**
         * [text] is after AssistantName.forParsing. [cameraActive]: camera mode is on screen;
         * [cameraOpen]: its screen exists, maybe stopped. "Stop camera" is always caught while
         * the screen is open, even with camera mode switched off: it is the way out.
         */
        fun of(
            text: String,
            on: (PhoneCommand) -> Boolean,
            cameraActive: Boolean = false,
            cameraOpen: Boolean = false,
            now: LocalTime = LocalTime.now(),
            startsConversation: Boolean = true,
            /** "Share my location with the assistant" is on: nearest-X words belong to the assistant, which has the location. */
            shareLocation: Boolean = false,
            /** The words are the assistant's own [[do: ...]]: a full street address is a long place. */
            directive: Boolean = false,
        ): CommandClaim? {
            val camera = CameraModeCommand.parse(text, cameraActive)
                ?: CameraModeCommand.parse(text, cameraOpen).takeIf { it == CameraModeCommand.LEAVE }
            if (camera != null && (camera == CameraModeCommand.LEAVE || on(PhoneCommand.CAMERA_MODE))) return Camera(camera)
            if (on(PhoneCommand.HELP) && HelpCommand.matches(text, startsConversation, cameraActive)) return Help
            // Parking before timers ("parking expires in 2 hours") and directions ("take me to my car").
            if (on(PhoneCommand.PARKING)) ParkingCommand.parse(text, now)?.let { return Parking(it) }
            // "Nearest X" is a search around the phone, never a destination: with the location shared, or
            // this switch off, it goes to the assistant and the navigation parser must not take it either.
            // The assistant's own "[[do: find the nearest gas station]]" (sent after the user's yes to "Can I use your
            // location?" or after a zip code reply) is the phone's search too: it never bounces back.
            NearbyCommand.parse(text)?.let { n ->
                return if (on(PhoneCommand.NEARBY) && (directive || !shareLocation)) Nearby(n) else null
            }
            if (on(PhoneCommand.NAVIGATION)) NavigationCommand.parse(text, directive)?.let { return Navigate(it) }
            if (on(PhoneCommand.STOPWATCH)) StopwatchCommand.parse(text)?.let { return Stopwatch(it) }
            if (on(PhoneCommand.SCREENSHOT)) ScreenshotCommand.parse(text)?.let { return Screenshot(it) }
            if (on(PhoneCommand.PHOTO)) PhotoCommand.parse(text)?.let { return Photo(it) }
            if (on(PhoneCommand.CALENDAR)) CalendarCommand.parse(text)?.let { return Calendar(it) }
            if (on(PhoneCommand.ALARMS)) AlarmCommand.parse(text, LocalDateTime.of(LocalDate.now(), now))?.let { return Alarm(it) }
            if (on(PhoneCommand.FLASHLIGHT)) FlashlightCommand.parse(text)?.let { return Flashlight(it) }
            if (on(PhoneCommand.VOLUME)) VolumeCommand.parse(text)?.let { return Volume(it) }
            if (on(PhoneCommand.REMINDERS)) ReminderCommand.parse(text, LocalDateTime.of(LocalDate.now(), now))?.let { return Reminder(it) }
            if (on(PhoneCommand.TIMERS)) TimerCommand.parse(text)?.let { return Timer(it) }
            if (on(PhoneCommand.MEDIA)) PlayCommand.parse(text)?.let { return Play(it) }
            MediaCommand.parse(text, closesOnThanks = !startsConversation)?.let { m ->
                val c = Media(m)
                if (on(c.command)) return c
            }
            if (on(PhoneCommand.OPEN_APP)) OpenAppCommand.parse(text)?.let { return OpenApp(it) }
            return null
        }

        private val JOIN = setOf("and", "then", "also")

        /**
         * Several volume or flashlight commands in one utterance ("set volume to 2 and then set volume to 8", or
         * the same with no joining word, as 2026-11-03 16:53 arrived): the claims in order, or null unless the
         * words split cleanly into two or more of them. Mute and the volume question are left whole, since they
         * are spoken before they act. Only used when the whole sentence claims nothing.
         */
        fun controlRun(text: String, on: (PhoneCommand) -> Boolean): List<CommandClaim>? {
            val words = text.trim().split(Regex("\\s+")).filter { it.lowercase() !in JOIN }
            if (words.size !in 2..30) return null
            val best = arrayOfNulls<List<CommandClaim>>(words.size + 1)
            best[0] = emptyList()
            for (i in 1..words.size) for (len in 1..minOf(9, i)) {
                val before = best[i - len] ?: continue
                val c = of(words.subList(i - len, i).joinToString(" "), on)
                    ?.takeIf { (it is Volume && it.cmd != VolumeCommand.Mute && it.cmd != VolumeCommand.Query) || it is Flashlight } ?: continue
                best[i] = before + c
                break
            }
            return best[words.size]?.takeIf { it.size >= 2 }
        }

        /**
         * "Call Sam" or "text Sam saying..." may start the call flow. A sentence that reads as a
         * text belongs to texts even when calls are on, so switching texts off never sends it
         * down the call path.
         */
        fun startsCallFlow(text: String, on: (PhoneCommand) -> Boolean): Boolean {
            if (TextCommand.parse(text) != null) return on(PhoneCommand.TEXTS)
            return (CallCommand.parse(text) != null || CallFlow.dialedNumber(text) != null) && on(PhoneCommand.CALLS)
        }

        /**
         * The switches as VoiceService reads them; a [[do: ...]] from the assistant passes every one
         * except Screenshots. A model that read hostile text must not be able to send the screen
         * to the assistant while the user has that switch off.
         */
        fun switches(off: Set<PhoneCommand>, directive: Boolean): (PhoneCommand) -> Boolean =
            { c -> if (c == PhoneCommand.SCREENSHOT) c !in off else directive || !c.switchable || c !in off }
    }
}
