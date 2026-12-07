package app.wakelark.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import app.wakelark.util.AppLogger

/** The Android side of [CallFlow]: reading contacts, dialling and answering. Names and numbers are never logged. */
object Dialer {
    private const val TAG = "Dialer"
    private const val CACHE_MS = 5 * 60_000L
    private var cache: List<CallFlow.Candidate> = emptyList()
    private var cachedAt = 0L

    /** The answer button of the ringing call's notification, set by MessageListener. A fallback for [answer]. */
    @Volatile var ringingAnswerAction: PendingIntent? = null

    private fun granted(context: Context, p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun canRead(context: Context) = granted(context, Manifest.permission.READ_CONTACTS)
    fun canCall(context: Context) = granted(context, Manifest.permission.CALL_PHONE)
    fun canSms(context: Context) = granted(context, Manifest.permission.SEND_SMS)

    /**
     * A new text by SMS, for "text Natalie saying ...". Replies to an existing chat go through
     * the messaging app's own notification instead (MessageListener), which needs no SMS
     * permission and works for WhatsApp and Signal too. Android files a text sent this way
     * in the phone's message history itself.
     */
    @SuppressLint("MissingPermission")
    fun sendSms(context: Context, number: String, body: String): Boolean {
        if (!canSms(context) || body.isBlank()) return false
        return try {
            val sms = if (android.os.Build.VERSION.SDK_INT >= 31) context.getSystemService(android.telephony.SmsManager::class.java)
                else @Suppress("DEPRECATION") android.telephony.SmsManager.getDefault()
            val parts = sms.divideMessage(body)
            if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null)
            else sms.sendTextMessage(number, null, body, null, null)
            AppLogger.i(TAG, "text sent by SMS (${body.length} chars)")
            true
        } catch (e: Exception) {
            AppLogger.e(TAG, "could not send the text", e)
            false
        }
    }

    /** Every phone number in the contacts, cached for a few minutes. */
    @Synchronized
    fun contacts(context: Context): List<CallFlow.Candidate> {
        if (!canRead(context)) return emptyList()
        val now = System.currentTimeMillis()
        if (now - cachedAt < CACHE_MS && cache.isNotEmpty()) return cache
        val out = mutableListOf<CallFlow.Candidate>()
        try {
            context.contentResolver.query(
                Phone.CONTENT_URI,
                arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.STARRED, Phone.IS_SUPER_PRIMARY),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    val number = c.getString(2) ?: continue
                    val kind = when (c.getInt(3)) {
                        Phone.TYPE_MOBILE, Phone.TYPE_WORK_MOBILE -> CallFlow.Kind.MOBILE
                        Phone.TYPE_HOME -> CallFlow.Kind.HOME
                        Phone.TYPE_WORK, Phone.TYPE_COMPANY_MAIN -> CallFlow.Kind.WORK
                        else -> CallFlow.Kind.OTHER
                    }
                    out += CallFlow.Candidate(c.getLong(0), name, number, kind, c.getInt(4) == 1, c.getInt(5) == 1)
                }
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "could not read contacts", e)
            return cache   // a partial list must not be served for the next 5 minutes
        }
        // The same number saved twice under one contact (SIM and Google copies) is one number.
        cache = out.distinctBy { it.contactId to it.number.filter(Char::isDigit).takeLast(10) }
        cachedAt = now
        AppLogger.i(TAG, "contacts read: ${cache.size} numbers")
        return cache
    }

    @SuppressLint("MissingPermission")
    fun place(context: Context, number: String): Boolean {
        if (!canCall(context)) return false
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.placeCall(Uri.fromParts("tel", number, null), Bundle())
            AppLogger.i(TAG, "call placed")
            true
        } catch (e: Exception) {
            AppLogger.e(TAG, "could not place the call", e)
            false
        }
    }

    /**
     * Answer the ringing call: the telecom API, then the headset call button, then the call
     * notification's Answer button, each checked against the ring ([AnswerChain]). The telecom
     * call is tried even when the permission check says no, because on the test phone that
     * check was false while the Phone permission showed as allowed.
     */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun answer(context: Context, handler: android.os.Handler, done: (Boolean) -> Unit) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val ways = listOf<Pair<String, () -> Boolean>>(
            "telecom" to {
                (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
                true
            },
            // A short press of a headset's call button answers a ringing call; the phone's call
            // service listens for it whether or not a headset is connected.
            "headset button" to {
                for (a in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP))
                    am.dispatchMediaKeyEvent(android.view.KeyEvent(a, android.view.KeyEvent.KEYCODE_HEADSETHOOK))
                true
            },
            "notification button" to { ringingAnswerAction?.let { it.send(); true } ?: false },
        )
        AnswerChain(
            ways,
            stillRinging = { am.mode == android.media.AudioManager.MODE_RINGTONE },
            schedule = { ms, f -> handler.postDelayed(f, ms) },
            log = { AppLogger.w(TAG, "answer: $it") },
        ) { way ->
            if (way != null) AppLogger.i(TAG, "call answered ($way)") else AppLogger.w(TAG, "call not answered: every way left it ringing")
            done(way != null)
        }.start()
    }
}
