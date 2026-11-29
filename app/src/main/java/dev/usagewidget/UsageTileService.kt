package dev.usagewidget

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.launch

/**
 * Quick Settings tile.
 *   title:    "5h 42% · 7d 18%"
 *   subtitle: "Updated 10:32 AM"  (or "10:32 AM · reason" after a failed refresh)
 * Tap = refresh. Long-press = open the app (via QS_TILE_PREFERENCES in the manifest).
 */
class UsageTileService : TileService() {

    override fun onStartListening() {
        render()
    }

    override fun onClick() {
        if (!Auth.signedIn(this)) {
            openApp()
            return
        }
        if (UsageRepo.refreshing) return
        val app = applicationContext
        // Main.immediate: runs synchronously up to the first suspension, so `refreshing`
        // is already true when render() below runs.
        UsageRepo.scope.launch {
            UsageRepo.refresh(app)
            render()
            requestUpdate(app)
        }
        render()
    }

    private fun render() {
        runCatching {
            val tile = qsTile ?: return
            val s = UsageRepo.load(this)
            tile.label = if (s.updatedAt == 0L) "Claude usage"
            else "5h ${Format.pct(s.fivePct)} · 7d ${Format.pct(s.sevenPct)}"
            tile.subtitle = when {
                UsageRepo.refreshing -> "Updating…"
                !Auth.signedIn(this) -> "Tap to sign in"
                s.updatedAt == 0L -> s.status.ifEmpty { "Tap to load" }
                else -> Format.updated(s.updatedAt, s.status)
            }
            tile.state = if (s.updatedAt > 0 && s.status.isEmpty()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.updateTile()
        }
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        /** Ask the system to re-bind the tile so it re-renders with fresh data. */
        fun requestUpdate(c: Context) {
            requestListeningState(c, ComponentName(c, UsageTileService::class.java))
        }
    }
}
