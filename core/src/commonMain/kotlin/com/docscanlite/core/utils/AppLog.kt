package com.docscanlite.core.utils

/**
 * Multiplatform logger with an in-memory ring buffer so Linux DevBench and LLM Debug Bridge
 * can inspect recent application diagnostics.
 */
object AppLog {
    private const val MAX_ENTRIES = 200
    private val entries = ArrayDeque<String>(MAX_ENTRIES)

    fun d(tag: String, message: String) {
        record("D", tag, message)
        platformLogDebug(tag, message)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) "$message (${throwable.message})" else message
        record("E", tag, full)
        platformLogError(tag, message, throwable)
    }

    fun recentLogs(): List<String> = entries.toList()

    fun clear() {
        entries.clear()
    }

    private fun record(level: String, tag: String, message: String) {
        if (entries.size >= MAX_ENTRIES) {
            entries.removeFirstOrNull()
        }
        entries.addLast("[$level/$tag] $message")
    }
}

internal expect fun platformLogDebug(tag: String, message: String)
internal expect fun platformLogError(tag: String, message: String, throwable: Throwable?)
