package app.wakelark.texts

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.wakelark.util.AppLogger

/**
 * Reads incoming message notifications from any app whose notification has a Reply
 * button (Google Messages, WhatsApp, Signal...) and replies through that same button,
 * so no SMS permission is needed. The user grants it once under Settings, "Read and reply
 * to texts". Message content and sender names are never logged: the debug log can be
 * uploaded to the server.
 */
class MessageListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (ringingCall(sbn)) return
            val parsed = parse(sbn) ?: return
            if (!Hub.markSeen(this, parsed.first.key, parsed.first.body, parsed.first.sentAt)) return
            if (Hub.isOwnEcho(parsed.first.key, parsed.first.body)) { dropped("own echo"); return }
            AppLogger.i(TAG, "incoming message from ${parsed.first.app} (${parsed.first.body.length} chars)")
            val settings = app.wakelark.settings.SettingsManager.getInstance(this)
            settings.noteMessageApp(parsed.pkg, parsed.first.app.ifBlank { parsed.pkg })
            // Settings "Read messages aloud" and its per-app list decide announcing AND sharing: a
            // message from an app that is switched off is neither announced nor sent to the assistant
            // or kept for it (v54: sharing used to ignore this list).
            if (!ReadAloudPolicy.allowed(settings.isReadMessagesAloud(), settings.getReadAppsOff(), parsed.pkg)) {
                AppLogger.i(TAG, "not read aloud or shared: ${if (settings.isReadMessagesAloud()) "app switched off" else "reading messages aloud is off"}")
                return
            }
            // Opt-in, off by default: only messages that passed the seen and
            // own-echo checks, so the assistant hears of each one once. Async, never blocks.
            // Sends only in Settings "Always share".
            InboxUploader.message(this, parsed.first)
            // "When I ask" keeps it on the phone instead; each call checks the mode.
            LocalInbox.message(this, parsed.first)
            Hub.post(parsed.first, parsed.reply, parsed.markRead)
        } catch (e: Exception) {
            AppLogger.e(TAG, "could not read a notification", e)
        }
    }

    /** Why a notification was not treated as a new message: a reason only, never content. */
    private fun dropped(reason: String) = AppLogger.i(TAG, "ignored: $reason")

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == Hub.ringingKey) Hub.callGone()
    }

    /**
     * A ringing call's notification (any dialer, and VoIP apps that use the call style):
     * hands the caller's name to VoiceService for "Call from Natalie. Answer?". The answer
     * button is kept as a fallback for answering. True when the notification was a call.
     */
    private fun ringingCall(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        if (n.category != Notification.CATEGORY_CALL || sbn.packageName == packageName) return false
        val extras = n.extras
        val callType = extras.getInt("android.callType", 0)  // Notification.EXTRA_CALL_TYPE, API 31
        val answer = n.actions?.firstOrNull { a -> ANSWER_LABEL.containsMatchIn(a.title?.toString().orEmpty()) }
        val ringing = if (callType != 0) callType == 1 else answer != null
        if (!ringing) {
            if (sbn.key == Hub.ringingKey) Hub.callGone()  // answered: the notification turned into an ongoing call
            return true
        }
        if (sbn.key == Hub.ringingKey) return true  // the same ring, updated
        val person = if (android.os.Build.VERSION.SDK_INT >= 33)  // the typed getParcelable is API 33 (lint, v68 audit: 31 crashed on Android 12)
            extras.getParcelable(Notification.EXTRA_CALL_PERSON, android.app.Person::class.java)?.name?.toString() else null
        val caller = person ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        AppLogger.i(TAG, "incoming call (${sbn.packageName})")
        app.wakelark.calls.Dialer.ringingAnswerAction = answer?.actionIntent
        Hub.ringing(sbn.key, caller)
        return true
    }

    /** A message, the button that replies to it, and the one that marks it read (null when the app has none). */
    private class Parsed(val first: TextReplyFlow.IncomingText, val reply: Notification.Action, val markRead: Notification.Action?, val pkg: String)

    private fun parse(sbn: StatusBarNotification): Parsed? {
        if (sbn.packageName == packageName) return null
        val n = sbn.notification ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) { dropped("group summary"); return null }
        val replyable = n.actions?.filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }.orEmpty()
        val reply = (if (android.os.Build.VERSION.SDK_INT >= 28)
            replyable.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY } else null)
            ?: replyable.firstOrNull() ?: run { if (n.category == Notification.CATEGORY_MESSAGE) dropped("no reply action"); return null }
        val extras = n.extras
        // androidx reads MessagingStyle on every API level; the platform accessors need 28+.
        val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val last = style?.messages?.lastOrNull()
        // The user's own reply echoing back after a send. Only a sender that matches the phone owner
        // is an echo; a null or blank sender is kept (OwnMessage).
        if (last != null) {
            val u = style?.user
            if (OwnMessage.isEcho(last.person?.name?.toString(), last.person?.key, u?.name?.toString(), u?.key)) { dropped("own echo"); return null }
        }
        val isGroup = style?.isGroupConversation == true
        val title = style?.conversationTitle?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val sender = last?.person?.name?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: return null
        val body = last?.text?.toString() ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return null
        if (body.isBlank()) { dropped("blank"); return null }
        // Shape and emoji codepoints only, never the words (ReactionShape): checks the reaction table against real notifications.
        ReactionShape.logLine(body)?.let { AppLogger.d(TAG, it) }
        // Apps re-post old conversations (an update, a reconnect): a WhatsApp message from
        // 13:40 was read out as new at 16:38 on 2026-10-26, after an app restart had emptied
        // the seen-list. The list is now kept across restarts; this is the backstop. Not
        // tighter: a message held up by a dead spot can arrive stamped well in the past.
        val sentAt = last?.timestamp ?: 0L
        if (sentAt > 0 && System.currentTimeMillis() - sentAt > STALE_MS) {
            AppLogger.i(TAG, "skipped a re-posted message from ${(System.currentTimeMillis() - sentAt) / 60_000} min ago")
            return null
        }
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { "" }
        val key = "${sbn.packageName}|${sbn.key}"
        // The app's own "Mark as read" button (API 28+), pressed once the message has been read out.
        val markRead = if (android.os.Build.VERSION.SDK_INT >= 28)
            n.actions?.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ } else null
        return Parsed(TextReplyFlow.IncomingText(key, app, sender, body, if (isGroup) title else null, sentAt), reply, markRead, sbn.packageName)
    }

    /** Process-wide link between the listener service and VoiceService. */
    object Hub {
        private val replyActions = LinkedHashMap<String, Notification.Action>()
        private val markReadActions = LinkedHashMap<String, Notification.Action>()
        private val seen = ArrayDeque<String>()

        private val lastSent = HashMap<String, String>()

        @Synchronized
        fun isOwnEcho(key: String, body: String) = lastSent[key]?.trim() == body.trim()

        /** Set by VoiceService; null when the voice service is not running. */
        @Volatile var onIncoming: ((TextReplyFlow.IncomingText) -> Unit)? = null
        @Volatile var onClear: (() -> Unit)? = null

        /**
         * Settings "Clear message history": forget held messages and the reply buttons that
         * carry them. The seen-list stays: it holds hashes, no text, and emptying it would
         * read out again every message still in the notification shade.
         */
        @Synchronized
        fun clearMessages() {
            replyActions.clear()
            markReadActions.clear()
            lastSent.clear()
            onClear?.invoke()
        }
        @Volatile var onRinging: ((String) -> Unit)? = null
        @Volatile var ringingKey: String? = null
            private set

        fun ringing(key: String, caller: String) {
            ringingKey = key
            onRinging?.invoke(caller)
        }

        /**
         * The ringing notification changed or went away: forget which one it was.
         */
        fun callGone() {
            ringingKey = null
        }

        private var loaded = false

        /** True the first time this message is seen. The list survives app restarts. */
        @Synchronized
        fun markSeen(context: Context, key: String, body: String, sentAt: Long = 0L): Boolean {
            val prefs = context.getSharedPreferences("texts_seen", Context.MODE_PRIVATE)
            if (!loaded) {
                loaded = true
                prefs.getString("ids", null)?.split('\n')?.filter { it.isNotEmpty() }?.forEach { seen.addLast(it) }
            }
            // Hashes only: the list is on the phone, but message text has no reason to be in it.
            // The send time is part of it: the same words sent twice are two messages
            // ("test" texted twice on 2026-10-27 19:14 was dropped as already seen).
            val id = "${key.hashCode()}|${body.hashCode()}|$sentAt"
            if (id in seen) return false
            seen.addLast(id)
            while (seen.size > 200) seen.removeFirst()
            prefs.edit().putString("ids", seen.joinToString("\n")).apply()
            return true
        }

        @Synchronized
        fun post(t: TextReplyFlow.IncomingText, action: Notification.Action, markRead: Notification.Action? = null) {
            replyActions[t.key] = action
            if (markRead != null) markReadActions[t.key] = markRead else markReadActions.remove(t.key)
            while (replyActions.size > 20) replyActions.remove(replyActions.keys.first())
            while (markReadActions.size > 20) markReadActions.remove(markReadActions.keys.first())
            onIncoming?.invoke(t)
        }

        /**
         * Press the notification's own "Mark as read" button, if the app gave one. Called only
         * when the message was read out to its end. Quietly does nothing otherwise.
         */
        fun markRead(key: String) {
            val action = synchronized(this) { markReadActions.remove(key) } ?: return
            try {
                action.actionIntent.send()
                AppLogger.i(TAG, "message marked read")
            } catch (e: PendingIntent.CanceledException) {
                AppLogger.w(TAG, "mark as read: the notification was already gone")
            } catch (e: Exception) {
                AppLogger.w(TAG, "mark as read failed: ${e.javaClass.simpleName}")
            }
        }

        /** Fill the notification's own Reply box and press send. */
        fun send(context: Context, t: TextReplyFlow.IncomingText, body: String): Boolean {
            val action = synchronized(this) { replyActions[t.key] } ?: return false
            return try {
                val inputs = action.remoteInputs ?: return false
                val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, body) } }
                val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                RemoteInput.addResultsToIntent(inputs, intent, results)
                synchronized(this) { lastSent[t.key] = body }
                action.actionIntent.send(context, 0, intent)
                AppLogger.i(TAG, "reply sent via ${t.app} (${body.length} chars)")
                true
            } catch (e: PendingIntent.CanceledException) {
                AppLogger.w(TAG, "reply failed: notification action was cancelled")
                false
            } catch (e: Exception) {
                AppLogger.e(TAG, "reply failed", e)
                false
            }
        }
    }

    companion object {
        private const val TAG = "MessageListener"
        private const val STALE_MS = 60 * 60_000L
        private val ANSWER_LABEL = Regex("^(?:answer|accept|pick up)", RegexOption.IGNORE_CASE)

        fun hasAccess(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(context, MessageListener::class.java).flattenToString()
            return flat.split(':').any { it == me }
        }

        fun accessSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
