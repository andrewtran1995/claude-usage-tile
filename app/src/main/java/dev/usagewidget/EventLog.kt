package dev.usagewidget

import android.content.Context
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Small rolling log of what each trigger did, so you can see the options in action. */
object EventLog {
    private const val MAX = 40
    private val fmt = DateTimeFormatter.ofPattern("MMM d HH:mm:ss")

    private fun p(c: Context) = c.getSharedPreferences("event_log", Context.MODE_PRIVATE)

    @Synchronized
    fun add(c: Context, source: String, outcome: String) {
        val stamp = Instant.now().atZone(ZoneId.systemDefault()).format(fmt)
        val lines = listOf("$stamp  $source → $outcome") + list(c)
        p(c).edit().putString("lines", lines.take(MAX).joinToString("\n")).apply()
    }

    fun list(c: Context): List<String> =
        p(c).getString("lines", "").orEmpty().split("\n").filter { it.isNotBlank() }

    fun clear(c: Context) = p(c).edit().remove("lines").apply()
}
