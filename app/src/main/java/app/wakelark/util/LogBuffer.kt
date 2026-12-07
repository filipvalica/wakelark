package app.wakelark.util

import java.text.SimpleDateFormat
import java.util.*
import kotlin.collections.ArrayDeque

/**
 * LogBuffer — circular in-memory buffer for in-app diagnostics.
 * Holds the last N log entries.
 */
class LogBuffer(private val maxSize: Int = 500) {
    
    data class LogEntry(
        val timestamp: Long = System.currentTimeMillis(),
        val level: Level,
        val tag: String,
        val message: String
    )
    
    enum class Level { DEBUG, INFO, WARN, ERROR }
    
    private val entries = ArrayDeque<LogEntry>()
    
    @Synchronized
    fun add(level: Level, tag: String, message: String) {
        if (entries.size >= maxSize) {
            entries.removeFirst()
        }
        entries.addLast(LogEntry(level = level, tag = tag, message = message))
    }
    
    @Synchronized
    fun getAll(): List<LogEntry> = entries.toList()
    
    @Synchronized
    fun clear() {
        entries.clear()
    }
    
    fun getFormatted(limit: Int = 50): String {
        val recent = synchronized(this) {
            if (entries.size > limit) entries.takeLast(limit) else entries.toList()
        }
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        return recent.joinToString("\n") { entry ->
            val time = sdf.format(Date(entry.timestamp))
            "[$time] [${entry.level.name[0]}] [${entry.tag}] ${entry.message}"
        }
    }
}
