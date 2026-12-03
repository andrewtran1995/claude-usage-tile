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

    /** "Updated 5m ago", or "5m ago · reason" when the last refresh failed. */
    fun updated(at: Long, status: String, now: Long = System.currentTimeMillis()): String {
        val ago = age(at, now)
        return if (status.isEmpty()) "Updated $ago" else "$ago · $status"
    }

    /** "just now", "5m ago", "2h 10m ago", "3d 4h ago". */
    fun age(at: Long, now: Long): String {
        val mins = ((now - at).coerceAtLeast(0)) / 60_000L
        val d = mins / 1440
        val h = (mins % 1440) / 60
        val m = mins % 60
        return when {
            mins < 1 -> "just now"
            d > 0 -> "${d}d ${h}h ago"
            h > 0 -> "${h}h ${m}m ago"
            else -> "${m}m ago"
        }
    }

    /** "3:15 PM" today, otherwise "Thu 9:00 AM". */
    fun clock(epochMs: Long): String {
        val t = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        return if (t.toLocalDate() == LocalDate.now()) t.format(time) else t.format(dayTime)
    }

    /** "in 2d 19h", "in 1h 48m", "in 12m"; "—" when unknown or past. */
    fun countdown(resetMs: Long?, now: Long): String {
        if (resetMs == null || resetMs <= now) return "—"
        val mins = (resetMs - now) / 60_000L
        val d = mins / 1440
        val h = (mins % 1440) / 60
        val m = mins % 60
        return when {
            d > 0 -> "in ${d}d ${h}h"
            h > 0 -> "in ${h}h ${m}m"
            else -> "in ${m}m"
        }
    }

    /** Absolute reset time, so it stays right between refreshes. */
    fun reset(iso: String?): String = Insights.parse(iso)?.let { clock(it) } ?: ""
}
