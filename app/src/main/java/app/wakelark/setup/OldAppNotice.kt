package app.wakelark.setup

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.Button
import app.wakelark.R

/**
 * The project's earlier app, Isaac Voice, listens for the same wake word. With both installed
 * they fight over the microphone, so the main screen and the guided setup say so, with a button
 * to the old app's info page where it can be uninstalled. Needs the package named under
 * `<queries>` in the manifest (Android 11+ hides other apps otherwise).
 */
object OldAppNotice {
    const val OLD_PACKAGE = "com.isaacvoice.app"

    /** Show only when the old app is there and this is not the old app itself. */
    fun shouldShow(oldInstalled: Boolean, ownPackage: String): Boolean = oldInstalled && ownPackage != OLD_PACKAGE

    fun installed(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(OLD_PACKAGE, 0)
        true
    } catch (_: Exception) { false }

    fun appInfoIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$OLD_PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Call from onResume: shows or hides the notice included from part_old_app_notice. */
    fun bind(activity: Activity) {
        val box = activity.findViewById<View>(R.id.old_app_notice) ?: return
        val show = shouldShow(installed(activity), activity.packageName)
        box.visibility = if (show) View.VISIBLE else View.GONE
        // Reset after AssistantNameUi.apply, which swaps "Isaac" for a renamed assistant: here
        // the word is the old app's own name.
        activity.findViewById<android.widget.TextView>(R.id.tv_old_app_notice)?.text = activity.getString(R.string.old_app_notice)
        activity.findViewById<Button>(R.id.btn_old_app_info)?.setOnClickListener {
            try { activity.startActivity(appInfoIntent()) } catch (_: Exception) { }
        }
    }
}
