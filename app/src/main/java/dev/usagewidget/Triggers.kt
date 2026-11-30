package dev.usagewidget

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Process
import kotlinx.coroutines.launch

/** Entry points for refreshes. Manual ones always run; automatic ones pass through [auto]'s checks. */
object Triggers {
    /** Tile tap, notification button, app button. */
    fun manual(c: Context, source: String) {
        val app = c.applicationContext
        UsageRepo.scope.launch { UsageRepo.refreshAndPublish(app, source) }
    }

    /** Automatic triggers: skip if data is fresh enough or the Claude-use gate says no. */
    fun auto(c: Context, source: String, maxAgeMin: Int) {
        val app = c.applicationContext
        if (!Auth.signedIn(app) || UsageRepo.refreshing) return
        val ageMs = System.currentTimeMillis() - UsageRepo.load(app).lastAttemptAt
        if (ageMs < maxAgeMin * 60_000L) {
            // Don't log the echo from our own post-refresh tile update.
            if (ageMs > 60_000L) EventLog.add(app, source, "skipped: last try ${ageMs / 60_000} min ago")
            return
        }
        if (Prefs.bool(app, Prefs.CLAUDE_GATE)) {
            val window = Prefs.int(app, Prefs.CLAUDE_GATE_MIN)
            val since = ClaudeUse.minutesSinceLastUse(app)
            if (since == null || since > window) {
                val why = when {
                    !ClaudeUse.hasAccess(app) -> "no usage access"
                    since == null -> "Claude not used today"
                    else -> "Claude last used $since min ago"
                }
                EventLog.add(app, source, "skipped: $why")
                return
            }
        }
        UsageRepo.scope.launch { UsageRepo.refreshAndPublish(app, source) }
    }
}

/** Receives notification-button taps and the reset alarm. */
class TriggerReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.getBooleanExtra(EXTRA_REDRAW, false)) {
            // Block boundary: redraw from cached data, no network.
            Notifier.update(c.applicationContext)
            return
        }
        val source = i.getStringExtra(EXTRA_SOURCE) ?: "unknown"
        val pending = goAsync()
        UsageRepo.scope.launch {
            try {
                UsageRepo.refreshAndPublish(c.applicationContext, source)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_SOURCE = "source"
        const val EXTRA_REDRAW = "redraw"
    }
}

/** One inexact, non-waking alarm just after the next window reset. Delivered next time the phone is awake. */
object ResetAlarm {
    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(c)
        am.cancel(pi)
        if (!Prefs.bool(c, Prefs.RESET_ALARM) || !Auth.signedIn(c)) return
        val s = UsageRepo.load(c)
        val now = System.currentTimeMillis()
        val next = listOfNotNull(Insights.parse(s.fiveReset), Insights.parse(s.sevenReset))
            .filter { it > now }
            .minOrNull() ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC, next + 60_000L, pi)
    }

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 2,
        Intent(c, TriggerReceiver::class.java).putExtra(TriggerReceiver.EXTRA_SOURCE, "limit reset"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}

/**
 * Unlock trigger. Android doesn't deliver USER_PRESENT to manifest receivers, so this only
 * works while the app's process is alive (it often is for a while after you use the tile or app).
 */
object UnlockWatcher {
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Triggers.auto(c, "unlock", Prefs.int(c, Prefs.UNLOCK_AGE))
        }
    }

    fun apply(c: Context) {
        val app = c.applicationContext
        val want = Prefs.bool(app, Prefs.UNLOCK)
        if (want && !registered) {
            val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                app.registerReceiver(receiver, filter)
            }
            registered = true
        } else if (!want && registered) {
            app.unregisterReceiver(receiver)
            registered = false
        }
    }
}

/** "Did I use Claude recently?" via Usage Access (granted by the user in system settings). */
object ClaudeUse {
    const val PACKAGE = "com.anthropic.claude"

    fun hasAccess(c: Context): Boolean {
        val ops = c.getSystemService(AppOpsManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        } else {
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Minutes since the Claude app was last in the foreground (today), or null if unknown. */
    fun minutesSinceLastUse(c: Context): Long? {
        if (!hasAccess(c)) return null
        val usm = c.getSystemService(UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 86_400_000L, now)
        val e = UsageEvents.Event()
        var last = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName == PACKAGE &&
                (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    e.eventType == UsageEvents.Event.ACTIVITY_PAUSED)
            ) {
                last = maxOf(last, e.timeStamp)
            }
        }
        return if (last == 0L) null else (now - last) / 60_000L
    }
}
