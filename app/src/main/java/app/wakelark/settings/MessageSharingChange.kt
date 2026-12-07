package app.wakelark.settings

import android.app.Activity
import android.widget.Toast
import app.wakelark.R
import app.wakelark.util.AppLogger

/**
 * What changing "Share incoming messages with the assistant" does besides saving it. Shared by
 * Settings and the guided setup, so "Run setup again" cannot leave behind what
 * Settings would have cleared.
 *
 * 2026-10-29: leaving "When I ask" drops what the phone kept for it (no mode would use it,
 * and it is message text). Leaving "Always share" offers to delete the server's copy now,
 * since the server keeps it for 24 h whatever the phone does; Clear message history also can.
 */
object MessageSharingChange {
    fun apply(activity: Activity, sm: SettingsManager, mode: MessageSharing) {
        val old = sm.getMessageSharing()
        if (mode == old) return
        sm.setMessageSharing(mode)
        AppLogger.i(activity.javaClass.simpleName, "Share incoming messages: ${mode.stored}")
        if (old == MessageSharing.ASK) app.wakelark.texts.LocalInbox.clear(activity)
        if (old == MessageSharing.ALWAYS && sm.wasShareMessages()) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.dialog_share_server_copy_title)
                .setMessage(R.string.dialog_share_server_copy_body)
                .setNegativeButton(R.string.btn_keep, null)
                .setPositiveButton(R.string.btn_delete) { _, _ -> clearServerCopy(activity, sm) }
                .show()
        }
    }

    private fun clearServerCopy(activity: Activity, sm: SettingsManager) {
        app.wakelark.texts.InboxUploader.clear(activity) { ok ->
            activity.runOnUiThread {
                if (ok && !sm.isShareMessages()) sm.forgetSharedMessages()
                Toast.makeText(activity,
                    if (ok) "Deleted the messages on the server"
                    else "The server could not be reached. Clear message history can try again later.",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The radio button id for a mode, and back, for the two screens' identical three-way groups. */
    fun fromRadio(id: Int): MessageSharing = when (id) {
        R.id.radio_share_ask -> MessageSharing.ASK
        R.id.radio_share_always -> MessageSharing.ALWAYS
        else -> MessageSharing.OFF
    }

    fun radioFor(mode: MessageSharing): Int = when (mode) {
        MessageSharing.ASK -> R.id.radio_share_ask
        MessageSharing.ALWAYS -> R.id.radio_share_always
        MessageSharing.OFF -> R.id.radio_share_off
    }
}
