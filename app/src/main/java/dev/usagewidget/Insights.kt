package dev.usagewidget

import java.time.OffsetDateTime

/** Derived signals: pace projections and the smart-mode decision. */
object Insights {
    const val FIVE_HOURS = 5 * 3_600_000L
    const val SEVEN_DAYS = 7 * 86_400_000L
    private const val MIN_ELAPSED = 10 * 60_000L // too early in a window to judge pace

    fun parse(iso: String?): Long? =
        iso?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }

    /**
     * When usage will hit 100% if it continues at the average rate since the window started.
     * Null when it won't hit the limit before the window resets (or there's not enough data).
     */
    fun projectFull(pct: Float?, resetIso: String?, windowMs: Long, at: Long): Long? {
        val reset = parse(resetIso) ?: return null
        if (pct == null || pct <= 0f || at <= 0L) return null
        if (pct >= 100f) return at
        val elapsed = at - (reset - windowMs)
        if (elapsed < MIN_ELAPSED) return null
        val ratePerMs = pct / elapsed
        val eta = at + ((100f - pct) / ratePerMs).toLong()
        return if (eta < reset) eta else null
    }

    fun paceLines(s: UsageRepo.Snapshot): List<String> = listOfNotNull(
        projectFull(s.fivePct, s.fiveReset, FIVE_HOURS, s.updatedAt)
            ?.let { "On pace to hit the 5h limit around ${Format.clock(it)}" },
        projectFull(s.sevenPct, s.sevenReset, SEVEN_DAYS, s.updatedAt)
            ?.let { "On pace to hit the weekly limit ${Format.clock(it)}" },
    )

    /** Smart mode: at/above the threshold, or projected to run out before reset. */
    fun isNotable(s: UsageRepo.Snapshot, threshold: Int): Boolean {
        if (s.updatedAt == 0L) return false
        val peak = maxOf(s.fivePct ?: 0f, s.sevenPct ?: 0f)
        return peak >= threshold || paceLines(s).isNotEmpty()
    }
}
