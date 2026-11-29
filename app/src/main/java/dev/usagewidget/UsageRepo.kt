package dev.usagewidget

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Fetches usage on demand and caches the last result. Nothing polls in the background. */
object UsageRepo {
    /** Process-wide scope so a refresh finishes even if the tile or a receiver goes away. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    var refreshing = false
        private set

    data class Snapshot(
        val fivePct: Float?,
        val fiveReset: String?,
        val sevenPct: Float?,
        val sevenReset: String?,
        val updatedAt: Long,      // last SUCCESSFUL fetch, 0 = never
        val lastAttemptAt: Long,  // last attempt of any kind (rate-limits auto triggers)
        val status: String        // last error, "" when fine
    )

    private fun prefs(c: Context) = c.getSharedPreferences("usage", Context.MODE_PRIVATE)

    fun load(c: Context): Snapshot {
        val p = prefs(c)
        return Snapshot(
            fivePct = p.getFloat("five_pct", -1f).takeIf { it >= 0f },
            fiveReset = p.getString("five_reset", null),
            sevenPct = p.getFloat("seven_pct", -1f).takeIf { it >= 0f },
            sevenReset = p.getString("seven_reset", null),
            updatedAt = p.getLong("updated_at", 0L),
            lastAttemptAt = p.getLong("last_attempt_at", 0L),
            status = p.getString("status", "").orEmpty()
        )
    }

    /**
     * Refresh, then update every surface (tile, notification, reset alarm) and log the outcome.
     * Sets [refreshing] before its first suspension point, so callers can render "Updating…".
     */
    suspend fun refreshAndPublish(c: Context, source: String) {
        val app = c.applicationContext
        if (refreshing) {
            EventLog.add(app, source, "skipped: already refreshing")
            return
        }
        refreshing = true
        UsageTileService.requestUpdate(app)
        val problem = try {
            prefs(app).edit().putLong("last_attempt_at", System.currentTimeMillis()).apply()
            fetchAndStore(app).also { prefs(app).edit().putString("status", it ?: "").apply() }
        } finally {
            refreshing = false
        }
        val s = load(app)
        EventLog.add(
            app, source,
            problem?.let { "failed: $it" } ?: "refreshed: 5h ${Format.pct(s.fivePct)}, 7d ${Format.pct(s.sevenPct)}"
        )
        Notifier.update(app)
        ResetAlarm.schedule(app)
        UsageTileService.requestUpdate(app)
    }

    /** Null on success, else a short reason. The last good numbers are kept on failure. */
    private suspend fun fetchAndStore(c: Context): String? {
        val token = when (val t = Auth.accessToken(c)) {
            is Auth.Token.Ok -> t.value
            is Auth.Token.Problem -> return t.reason
        }
        var res = UsageApi.fetch(token)

        // Server can revoke a token before its expiry time; refresh once and retry.
        if (res is UsageApi.Result.Rejected && res.code == 401) {
            val retry = when (val t = Auth.accessToken(c, forceRefresh = true)) {
                is Auth.Token.Ok -> t.value
                is Auth.Token.Problem -> return t.reason
            }
            res = UsageApi.fetch(retry)
        }

        return when (res) {
            is UsageApi.Result.Ok -> {
                val u = res.usage
                prefs(c).edit()
                    .putFloat("five_pct", u.fiveHour?.pct?.toFloat() ?: -1f)
                    .putString("five_reset", u.fiveHour?.resetsAt)
                    .putFloat("seven_pct", u.sevenDay?.pct?.toFloat() ?: -1f)
                    .putString("seven_reset", u.sevenDay?.resetsAt)
                    .putLong("updated_at", System.currentTimeMillis())
                    .apply()
                null
            }
            is UsageApi.Result.Rejected ->
                if (res.code == 401) "signed out, sign in again" else "no access (HTTP 403)"
            is UsageApi.Result.Failed -> "failed: ${res.reason}"
        }
    }
}
