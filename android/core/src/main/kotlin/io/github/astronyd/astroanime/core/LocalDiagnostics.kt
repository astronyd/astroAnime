package io.github.astronyd.astroanime.core

import java.time.Instant
import java.util.ArrayDeque

data class DiagnosticEvent(
    val timestamp: String,
    val category: String,
    val message: String,
)

/**
 * Privacy-first in-memory diagnostic ring buffer.
 * Strictly strips tokens, secrets, auth headers, and query credentials.
 * Never transmits anything off-device.
 */
object LocalDiagnostics {
    private const val MAX_EVENTS = 120
    private val events = ArrayDeque<DiagnosticEvent>(MAX_EVENTS)

    fun record(category: String, message: String) {
        val clean = sanitize(message)
        synchronized(events) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(
                DiagnosticEvent(
                    timestamp = Instant.now().toString(),
                    category = category.uppercase().take(24),
                    message = clean,
                ),
            )
        }
    }

    fun snapshot(limit: Int = 80): List<DiagnosticEvent> = synchronized(events) {
        events.toList().takeLast(limit.coerceIn(1, MAX_EVENTS))
    }

    fun exportText(limit: Int = 80): String = snapshot(limit).joinToString("\n") { ev ->
        "[${ev.timestamp}] [${ev.category}] ${ev.message}"
    }.ifBlank { "No local diagnostic events recorded in this session." }

    fun clear() {
        synchronized(events) {
            events.clear()
        }
    }

    fun sanitize(raw: String): String {
        var text = raw.replace(Regex("""https?://[^\s"'<>]+""")) { m ->
            PrivacyGate.redactUrl(m.value)
        }
        text = text.replace(
            Regex("""(?i)\b(bearer)\s+[^\s,;]+"""),
            "Bearer REDACTED",
        )
        text = text.replace(
            Regex("""(?i)(authorization|x-emby-token|token|api[-_]?key|password|secret)\s*[:=]\s*[^\s,;]+"""),
        ) { mr ->
            val key = mr.groupValues[1]
            "$key=REDACTED"
        }
        return text.take(500)
    }
}
