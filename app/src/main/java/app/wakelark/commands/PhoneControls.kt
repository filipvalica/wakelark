package app.wakelark.commands

import android.content.Context
import android.os.Handler
import app.wakelark.alarms.AlarmRunner
import app.wakelark.flashlight.FlashlightControl
import app.wakelark.flashlight.FlashlightReply
import app.wakelark.volume.VolumeCommand
import app.wakelark.volume.VolumeControl

/**
 * Runs the v47 phone controls (alarms, volume, flashlight) for a [CommandClaim] and reports the one
 * short line. The service decides how the line is delivered: [report]'s `toneOk` says a short tone
 * may stand in for it when the cue style is Tones (a confirmation that carries no information
 * beyond "done"); everything else is spoken.
 */
class PhoneControls(private val context: Context, handler: Handler) {
    private val alarms = AlarmRunner(context, handler)

    /** Drops a delayed Clock-app read-back that has not been spoken yet (service stopped, new utterance). */
    fun cancelPending() = alarms.cancelPending()

    fun run(claim: CommandClaim, ringingAnswered: Boolean, report: (line: String, toneOk: Boolean, after: (() -> Unit)?) -> Unit) {
        when (claim) {
            is CommandClaim.Alarm -> alarms.run(claim.cmd, ringingAnswered) { report(it, false, null) }
            is CommandClaim.Volume -> {
                val r = VolumeControl.run(context, claim.cmd)
                val line = r.line
                // A tone cannot say "muted" (and cannot be heard on a muted stream), nor an error or "at maximum".
                // Anything that goes silent (r.after) is spoken first and applied once the line is done.
                val quiet = r.after != null || claim.cmd == VolumeCommand.Mute || claim.cmd == VolumeCommand.Query || line == "Volume 0."
                val changed = !quiet && !line.startsWith("Volume is") && !line.startsWith("The phone is") && !line.startsWith("Android") && !line.startsWith("I couldn't") && !line.startsWith("I can't")
                report(line, changed, r.after)
            }
            is CommandClaim.Flashlight -> {
                FlashlightControl.run(context, claim.cmd) { result -> report(FlashlightReply.line(result), FlashlightReply.toneOk(result), null) }
            }
            else -> Unit
        }
    }
}
