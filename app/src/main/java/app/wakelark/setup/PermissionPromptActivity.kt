package app.wakelark.setup

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import app.wakelark.R
import app.wakelark.service.VoiceService
import app.wakelark.util.AppLogger

/**
 * The small question shown the first time a command needs a permission (JustInTime): the
 * reason in one line, Allow and Not now, then Android's own dialog. Transparent, so it
 * floats over whatever is on screen, and gone as soon as it is answered. Started by the
 * voice service, from a notification tap when the app is not on screen.
 */
class PermissionPromptActivity : AppCompatActivity() {
    private lateinit var feature: JustInTime.Feature
    private var asked: List<String> = emptyList()
    private var launched = false

    private val launcher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val ok = AppPermissions.allGranted(this, asked)
        record(this, feature, if (ok) JustInTime.Outcome.ALLOWED else JustInTime.Outcome.ANDROID_REFUSED)
        AppLogger.i(TAG, "${feature.name.lowercase()} ${if (ok) "allowed" else "not allowed"}")
        // The service adds the camera or location type to itself while the app is on screen.
        if (ok) try { startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_REFRESH_SETTINGS)) } catch (_: Exception) { }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        feature = JustInTime.Feature.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_FEATURE) } ?: run { finish(); return }
        asked = AppPermissions.missing(this, permissionsFor(this, feature))
        if (asked.isEmpty()) { record(this, feature, JustInTime.Outcome.ALLOWED); finish(); return }
        launched = savedInstanceState?.getBoolean(STATE_LAUNCHED) == true
        if (!JustInTime.showQuestion(launched)) return  // Android's question is already up
        val name = getString(R.string.app_name)
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(reasonFor(feature), name))
            .setPositiveButton(R.string.jit_allow) { _, _ -> launched = true; launcher.launch(asked.toTypedArray()) }
            .setNegativeButton(R.string.jit_not_now) { _, _ -> record(this, feature, JustInTime.Outcome.NOT_NOW); finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCHED, launched)
    }

    companion object {
        private const val TAG = "PermissionPrompt"
        private const val STATE_LAUNCHED = "launched"
        const val EXTRA_FEATURE = "feature"

        fun permissionsFor(context: Context, f: JustInTime.Feature): List<String> = when (f) {
            JustInTime.Feature.CAMERA -> AppPermissions.CAMERA
            JustInTime.Feature.CONTACTS -> AppPermissions.CALLS
            JustInTime.Feature.CALL -> AppPermissions.CALLS
            JustInTime.Feature.SMS -> AppPermissions.TEXTS
            JustInTime.Feature.LOCATION -> AppPermissions.location(context)
            JustInTime.Feature.CALENDAR -> AppPermissions.CALENDAR
        }

        private fun reasonFor(f: JustInTime.Feature) = when (f) {
            JustInTime.Feature.CAMERA -> R.string.jit_camera_reason
            JustInTime.Feature.CONTACTS, JustInTime.Feature.CALL -> R.string.jit_contacts_reason
            JustInTime.Feature.SMS -> R.string.jit_sms_reason
            JustInTime.Feature.LOCATION -> R.string.jit_location_reason
            JustInTime.Feature.CALENDAR -> R.string.jit_calendar_reason
        }

        fun intent(context: Context, f: JustInTime.Feature): Intent =
            Intent(context, PermissionPromptActivity::class.java).putExtra(EXTRA_FEATURE, f.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)

        fun refusals(context: Context, f: JustInTime.Feature): Int =
            context.getSharedPreferences("permissions", Context.MODE_PRIVATE).getInt(f.prefKey, 0)

        private fun record(context: Context, f: JustInTime.Feature, outcome: JustInTime.Outcome) {
            val p = context.getSharedPreferences("permissions", Context.MODE_PRIVATE)
            p.edit().putInt(f.prefKey, JustInTime.refusalsAfter(p.getInt(f.prefKey, 0), outcome)).apply()
        }
    }
}
