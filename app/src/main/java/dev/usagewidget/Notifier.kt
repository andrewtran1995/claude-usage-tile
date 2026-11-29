package dev.usagewidget

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import kotlin.math.roundToInt

/** The shade notification: bars, reset times, pace warnings, and a Refresh button. Silent, no polling. */
object Notifier {
    private const val CHANNEL = "usage"
    private const val ID = 1

    fun createChannel(c: Context) {
        val ch = NotificationChannel(CHANNEL, "Usage", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Claude usage bars. Silent."
            setShowBadge(false)
        }
        c.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }

    fun canPost(c: Context) = Build.VERSION.SDK_INT < 33 ||
        c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun shouldShow(c: Context, s: UsageRepo.Snapshot): Boolean {
        if (!Auth.signedIn(c) || s.updatedAt == 0L) return false
        return when (Prefs.notifMode(c)) {
            Prefs.NotifMode.OFF -> false
            Prefs.NotifMode.ALWAYS -> true
            Prefs.NotifMode.SMART -> Insights.isNotable(s, Prefs.int(c, Prefs.THRESHOLD))
        }
    }

    fun update(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        val s = UsageRepo.load(c)
        if (!shouldShow(c, s) || !canPost(c)) {
            nm.cancel(ID)
            return
        }

        val pace = Insights.paceLines(s)
        val big = RemoteViews(c.packageName, R.layout.notif_usage).apply {
            setTextViewText(R.id.five_label, "5-hour  ${Format.pct(s.fivePct)}")
            setTextViewText(R.id.five_reset, Format.reset(s.fiveReset).let { if (it.isEmpty()) "" else "resets $it" })
            setProgressBar(R.id.five_bar, 100, (s.fivePct ?: 0f).roundToInt().coerceIn(0, 100), false)
            setTextViewText(R.id.seven_label, "Weekly  ${Format.pct(s.sevenPct)}")
            setTextViewText(R.id.seven_reset, Format.reset(s.sevenReset).let { if (it.isEmpty()) "" else "resets $it" })
            setProgressBar(R.id.seven_bar, 100, (s.sevenPct ?: 0f).roundToInt().coerceIn(0, 100), false)
            setTextViewText(R.id.pace, pace.joinToString("\n"))
            setViewVisibility(R.id.pace, if (pace.isEmpty()) View.GONE else View.VISIBLE)
        }

        val refresh = PendingIntent.getBroadcast(
            c, 1,
            Intent(c, TriggerReceiver::class.java).putExtra(TriggerReceiver.EXTRA_SOURCE, "notification"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )

        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(smallIcon(c, s))
            .setContentTitle("5h ${Format.pct(s.fivePct)} · 7d ${Format.pct(s.sevenPct)}")
            .setContentText(pace.firstOrNull() ?: Format.reset(s.fiveReset).let { if (it.isEmpty()) "" else "5h resets $it" })
            .setSubText(if (UsageRepo.refreshing) "Updating…" else Format.updated(s.updatedAt, s.status))
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomBigContentView(big)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(c, R.drawable.ic_tile), "Refresh", refresh
                ).build()
            )
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(Prefs.notifMode(c) == Prefs.NotifMode.ALWAYS)
            .setCategory(Notification.CATEGORY_STATUS)
            .build()
        nm.notify(ID, n)
    }

    /** Status-bar icon: the 5h percentage drawn as a number, or the gauge icon. */
    private fun smallIcon(c: Context, s: UsageRepo.Snapshot): Icon {
        val pct = s.fivePct?.roundToInt()
        if (!Prefs.bool(c, Prefs.STATUS_NUMBER) || pct == null) {
            return Icon.createWithResource(c, R.drawable.ic_tile)
        }
        val text = pct.coerceIn(0, 100).toString()
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = when (text.length) { 1 -> 84f; 2 -> 72f; else -> 50f }
        }
        val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
        Canvas(bmp).drawText(text, size / 2f, y, paint)
        return Icon.createWithBitmap(bmp)
    }
}
