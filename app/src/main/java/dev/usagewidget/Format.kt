package dev.usagewidget

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

object Format {
    private val time = DateTimeFormatter.ofPattern("h:mm a")
    private val dayTime = DateTimeFormatter.ofPattern("EEE h:mm a")
    private val dateTime = DateTimeFormatter.ofPattern("MMM d, h:mm a")

    fun pct(v: Float?): String = v?.let { "${it.roundToInt()}%" } ?: "–"

    /** "Updated 10:32 AM", or "10:32 AM · reason" when the last refresh failed. */
    fun updated(at: Long, status: String): String {
        val t = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
        val stamp = if (t.toLocalDate() == LocalDate.now()) t.format(time) else t.format(dateTime)
        return if (status.isEmpty()) "Updated $stamp" else "$stamp · $status"
    }

    /** "3:15 PM" today, otherwise "Thu 9:00 AM". */
    fun clock(epochMs: Long): String {
        val t = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        return if (t.toLocalDate() == LocalDate.now()) t.format(time) else t.format(dayTime)
    }

    /** Absolute reset time, so it stays right between refreshes. */
    fun reset(iso: String?): String = Insights.parse(iso)?.let { clock(it) } ?: ""
}
