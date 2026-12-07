package app.wakelark.alarms

import app.wakelark.util.SpokenText

/**
 * "Show my alarms", "show my timers", "open alarms and timers": opens the Alarms & timers screen (ui/AlarmsTimersActivity),
 * which lists Wakelark's own alarms, timers, reminders and the stopwatch. "List my alarms" is not this: it is read out
 * ([AlarmCommand.Query]). Whole sentence only, so "show me a timer recipe" stays with the assistant.
 */
object AlarmsScreenCommand {
    const val OPENING_LINE = "Opening alarms and timers."

    private val WHAT = "(?:alarms?|timers?|alarm clocks?|alarms? and timers?|timers? and alarms?|alarms?,? timers?,? and (?:the )?stopwatch|stopwatch(?:es)?|stopwatch(?:es)? and timers?|timers? and (?:the )?stopwatch(?:es)?|alarms? (?:and|&) timers?)"
    private val OPEN = Regex("^(?:please )?(?:show|open|display|bring up|pull up|go to|take me to)(?: me)?(?: the| my| all)? ($WHAT)(?: (?:screen|page|list|view))?(?: please)?$")

    /** True when [utterance] asks to see the screen. */
    fun matches(utterance: String): Boolean {
        val s = SpokenText.norm(utterance.replace("&", " and "), digits = false)
        return s.split(' ').size <= 9 && OPEN.matches(s)
    }
}
