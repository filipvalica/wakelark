package app.wakelark.parking

import app.wakelark.media.MediaCommand

/**
 * "Cancel" said while the phone waits for a location fix (or any other held turn). The mic is
 * open only for this: nothing else said during the wait is acted on.
 *
 * Whole utterance only, so "cancel my subscription" never ends the wait by accident.
 */
object WorkCancel {
    private val STOP = Regex("^(?:stop|stop it|stop that|abort|forget that|skip it|leave it)(?: please| now)?$")

    fun isCancel(utterance: String): Boolean {
        val said = MediaCommand.norm(utterance).replace(Regex("^(?:(?:hey )?isaac )"), "").trim()
        if (said.isEmpty()) return false
        return MediaCommand.parse(said) == MediaCommand.STOP_LISTENING || STOP.matches(said)
    }
}
