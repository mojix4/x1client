package app.xo.win

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque

/** What happened to the connection and when (connect, switch, Xray exits, health, kill switch): for the report. */
object Timeline {
    private val items = ArrayDeque<String>()
    private val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    fun add(what: String) {
        val line = LocalDateTime.now().format(fmt) + "  " + what.replace('\n', ' ').take(400)
        synchronized(items) { items.addLast(line); while (items.size > 200) items.removeFirst() }
    }

    fun text(): String = synchronized(items) { items.joinToString("\n") }
    fun clear() = synchronized(items) { items.clear() }
}
