package com.aethercam.device

/** Recent events, kept in memory only. Never log file paths of photos or anything personal. */
object EventLog {
    private const val CAPACITY = 200
    private val lines = ArrayDeque<Pair<Long, String>>()

    @Synchronized
    fun add(message: String, timeMillis: Long = System.currentTimeMillis()) {
        lines.addLast(timeMillis to message.replace('\n', ' ').take(300))
        while (lines.size > CAPACITY) lines.removeFirst()
    }

    fun error(message: String, cause: Throwable) =
        add("$message: ${cause.javaClass.simpleName}: ${cause.message.orEmpty()}")

    @Synchronized
    fun snapshot(): List<Pair<Long, String>> = lines.toList()

    @Synchronized
    fun clear() = lines.clear()
}

/** Plain-text report the user can save and share by choice. The app never sends it. */
object DiagnosticsReport {
    fun build(sections: Map<String, Map<String, String>>, events: List<Pair<Long, String>>): String =
        buildString {
            appendLine("AetherCam diagnostics. Contains no photos and no location.")
            sections.forEach { (title, values) ->
                appendLine()
                appendLine("[$title]")
                values.forEach { (key, value) -> appendLine("$key: $value") }
            }
            appendLine()
            appendLine("[recent events]")
            events.forEach { (time, message) -> appendLine("$time $message") }
        }
}
