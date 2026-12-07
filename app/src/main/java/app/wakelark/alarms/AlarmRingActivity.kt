package app.wakelark.alarms

import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import app.wakelark.timers.TimerManager
import app.wakelark.util.AppLogger

/**
 * The ringing screen: shown over the lock screen by the alarm's full-screen intent, or when the notification is
 * tapped, with the alarm's time and two big buttons, Snooze and Stop. Both go through [TimerReceiver], the same path
 * as the notification buttons, so voice, notification and screen all stop the same ring ([AlarmRinger]).
 */
class AlarmRingActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getIntExtra(TimerManager.EXTRA_ID, -1)
        val label = intent.getStringExtra(TimerManager.EXTRA_LABEL)
        val pad = dp(24)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_LINE) ?: "Alarm"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(48))
        })
        fun button(text: String, action: String) = MaterialButton(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setOnClickListener {
                sendBroadcast(TimerManager.actionIntent(this@AlarmRingActivity, action, id, label))
                finish()
            }
        }
        val lp = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(88)).apply { topMargin = dp(16) } }
        root.addView(button("Snooze", TimerManager.ACTION_SNOOZE), lp())
        root.addView(button("Stop", TimerManager.ACTION_DISMISS), lp())
        setContentView(root)
        AlarmRinger.onStopped = closeOnStop
        if (!AlarmRinger.isRinging) {
            AppLogger.i("AlarmRing", "ring screen for alarm $id closed at once: nothing is ringing")
            finish()
        } else AppLogger.i("AlarmRing", "ring screen shown for alarm $id")
    }

    private val closeOnStop: () -> Unit = { if (!isFinishing) finish() }

    override fun onDestroy() {
        // Only our own callback: a newer ringing screen may have set its own.
        if (AlarmRinger.onStopped === closeOnStop) AlarmRinger.onStopped = null
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_LINE = "line"
    }
}
