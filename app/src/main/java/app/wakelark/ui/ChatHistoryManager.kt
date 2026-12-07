package app.wakelark.ui

import android.content.Context
import app.wakelark.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persists chat history to a JSON file in internal storage.
 * Loads on startup, saves after each message add/append.
 * Keeps the last [maxMessages] to avoid unbounded growth.
 */
class ChatHistoryManager(private val context: Context) {

    // About 2.5 days of heavy voice use (190 turns = 380 messages on 2026-10-24); the old 200 did not last a day.
    private val maxMessages = 1000

    // While test mode is on the rig's turns go to their own chat (v0.74, the owner's question 2026-11-22: does testing
    // clutter my profile?). The owner's chat file is not touched, so test mode off shows it again as it was.
    private val file: File
        get() = File(context.filesDir, if (loadedTest) TEST_FILE else FILE)

    init {
        synchronized(companionLock) {
            if (!isInitialized) {
                loadedTest = app.wakelark.testmode.TestMode.runId() != null
                _messages.value = loadFromDisk()
                isInitialized = true
            }
        }
    }

    /** Switch to the test chat when test mode came on (a fresh one each time), back to the owner's when it went off. */
    private fun followTestMode() {
        synchronized(companionLock) {
            val test = app.wakelark.testmode.TestMode.runId() != null
            if (test == loadedTest) return
            if (test) File(context.filesDir, TEST_FILE).delete()
            loadedTest = test
            _messages.value = loadFromDisk()
            AppLogger.i(TAG, if (test) "Test mode: the rig's turns go to a separate chat" else "Test mode off: the owner's chat is back (${_messages.value.size} messages)")
        }
    }

    fun observe(): StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    /**
     * Load persisted messages. Returns empty list if no history or on error.
     */
    fun load(): List<ChatMessage> { followTestMode(); return _messages.value }

    private fun loadFromDisk(): List<ChatMessage> {
        try {
            if (!file.exists()) return emptyList()
            val text = file.readText().ifBlank { return emptyList() }
            val array = JSONArray(text)
            val messages = mutableListOf<ChatMessage>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                messages.add(
                    ChatMessage(
                        text = obj.getString("text"),
                        isUser = obj.getBoolean("isUser"),
                        timestamp = obj.getLong("timestamp"),
                        isError = obj.optBoolean("isError", false),
                        images = obj.optJSONArray("images")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
                        fromTexts = obj.optBoolean("fromTexts", false),
                        audio = obj.optString("audio").takeIf { obj.has("audio") && it.isNotBlank() },
                        partImage = obj.optString("partImage").takeIf { obj.has("partImage") && it.isNotBlank() },
                        modelUrl = obj.optString("modelUrl").takeIf { obj.has("modelUrl") && it.isNotBlank() }
                    )
                )
            }
            AppLogger.d(TAG, "Loaded ${messages.size} chat messages from history")
            return messages
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to load chat history", e)
            // Keep the unreadable file: the next save would otherwise replace the only copy.
            try { file.renameTo(File(context.filesDir, "chat_history.corrupt-${System.currentTimeMillis()}.json")) } catch (_: Exception) { }
            return emptyList()
        }
    }

    /**
     * Persist the full message list to disk.
     */
    @Synchronized
    fun save(messages: List<ChatMessage>) {
        try {
            val trimmed = if (messages.size > maxMessages) {
                messages.takeLast(maxMessages)
            } else {
                messages
            }
            _messages.value = trimmed
            val array = JSONArray()
            for (msg in trimmed) {
                val obj = JSONObject().apply {
                    put("text", msg.text)
                    put("isUser", msg.isUser)
                    put("timestamp", msg.timestamp)
                    put("isError", msg.isError)
                    if (msg.images.isNotEmpty()) put("images", JSONArray(msg.images))
                    if (msg.fromTexts) put("fromTexts", true)
                    msg.audio?.let { put("audio", it) }
                    msg.partImage?.let { put("partImage", it) }
                    msg.modelUrl?.let { put("modelUrl", it) }
                }
                array.put(obj)
            }
            // Through AtomicFile: a crash or a full disk mid-write leaves the old file, not a truncated one.
            val atomic = androidx.core.util.AtomicFile(file)
            val out = atomic.startWrite()
            try {
                out.write(array.toString().toByteArray())
                atomic.finishWrite(out)
            } catch (e: Exception) {
                atomic.failWrite(out)
                throw e
            }
            AppLogger.d(TAG, "Saved ${trimmed.size} chat messages to history")
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to save chat history", e)
        }
    }

    fun appendUserMessage(text: String, images: List<String> = emptyList(), fromTexts: Boolean = false): List<ChatMessage> = appendMessage(
        ChatMessage(text = text, isUser = true, images = images, fromTexts = fromTexts)
    )

    fun appendAssistantMessage(text: String, fromTexts: Boolean = false, audio: String? = null): List<ChatMessage> = appendMessage(
        ChatMessage(text = text, isUser = false, fromTexts = fromTexts, audio = audio)
    )

    /** A /part approval card: the render inline and a View 3D button when [modelUrl] is set (ui/ModelViewer.kt). */
    fun appendPartCard(text: String, image: String, modelUrl: String?): List<ChatMessage> = appendMessage(
        ChatMessage(text = text, isUser = false, partImage = image, modelUrl = modelUrl)
    )

    /**
     * Append an error message to the chat. Displayed as a user bubble in red
     * to indicate the user's transcribed text was not delivered due to an error.
     */
    fun appendErrorMessage(text: String): List<ChatMessage> = appendMessage(
        ChatMessage(text = text, isUser = true, isError = true)
    )

    @Synchronized
    private fun appendMessage(message: ChatMessage): List<ChatMessage> {
        val updated = load() + message
        save(updated)
        return updated
    }

    /**
     * Settings "Clear message history": drop the incoming-message lines
     * (announcements, read-outs, replies) and keep the rest of the conversation.
     */
    @Synchronized
    fun clearTexts(): Int {
        val all = load()
        val kept = all.filterNot { it.fromTexts }
        if (kept.size != all.size) save(kept)
        AppLogger.i(TAG, "Cleared ${all.size - kept.size} message lines from chat history")
        return all.size - kept.size
    }

    /** Clear all persisted history. */
    fun clear() {
        try {
            if (file.exists()) file.delete()
            _messages.value = emptyList()
            AppLogger.i(TAG, "Chat history cleared")
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to clear chat history", e)
        }
    }

    /**
     * Process-global singleton state for a single-conversation design.
     *
     * [_messages] and [isInitialized] are intentionally held at companion (class) level rather
     * than instance level so that the message list survives across Activity re-creations (e.g.
     * theme changes, orientation). Only one logical conversation exists at a time; all
     * [ChatHistoryManager] instances share the same in-memory message state and the same
     * backing file, coordinated through [companionLock].
     */
    companion object {
        private const val TAG = "ChatHistoryManager"
        private const val FILE = "chat_history.json"
        private const val TEST_FILE = "chat_history.test.json"
        @Volatile private var loadedTest = false
        private val companionLock = Any()
        private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())

        @Volatile
        private var isInitialized = false
    }
}
