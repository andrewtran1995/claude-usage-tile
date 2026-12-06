package dev.usagewidget

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import kotlin.math.roundToInt

/**
 * The shade notification, "time blocks" design:
 *  - each window is split into blocks of time (5 x 1 hour, 7 x 1 day)
 *  - lighter fill = time already passed, colored fill = usage
 *  - colors: accent below 50%, amber from 50%, red from 80%
 *  - expanded: live 5h countdown (system Chronometer), weekly "resets in 2d 19h", pace warning
 * Redraws at each block boundary from cached data (no network) so the passed shading stays right.
 */
object Notifier {
    private const val CHANNEL = "usage"
    private const val ID = 1

    fun createChannel(c: Context) {
        val ch = NotificationChannel(CHANNEL, "Usage", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Claude usage. Silent."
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

    private data class Palette(val accent: Int, val amber: Int, val red: Int, val passed: Int, val track: Int, val text: Int)

    private fun palette(c: Context): Palette {
        val night = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) {
            Palette(0xFF7FA8FF.toInt(), 0xFFF0B44C.toInt(), 0xFFFF6B6B.toInt(), 0xFF6B6B75.toInt(), 0xFF3D3D44.toInt(), 0xFFECECF0.toInt())
        } else {
            Palette(0xFF2F62D9.toInt(), 0xFFA86A00.toInt(), 0xFFC8262C.toInt(), 0xFFB9BCC6.toInt(), 0xFFE3E4EA.toInt(), 0xFF1B1B1F.toInt())
        }
    }

    private fun Palette.forPct(p: Float) = when {
        p >= 80f -> red
        p >= 50f -> amber
        else -> accent
    }

    private fun Palette.textForPct(p: Float) = if (p >= 50f) forPct(p) else text

    /** Fraction (0..1) of the window that has passed, from its reset time. */
    private fun elapsed(resetIso: String?, windowMs: Long, now: Long): Float {
        val reset = Insights.parse(resetIso) ?: return 0f
        return ((now - (reset - windowMs)).toFloat() / windowMs).coerceIn(0f, 1f)
    }

    /** Live "Checked 05:23 ago" label, ticked by the system (the timer format itself is fixed). */
    private fun RemoteViews.setAge(viewId: Int, s: UsageRepo.Snapshot, now: Long) {
        val ageMs = (now - s.updatedAt).coerceAtLeast(0)
        val label = if (s.status.isEmpty()) "Checked %s ago" else "Checked %s ago · ${s.status}"
        setChronometer(viewId, SystemClock.elapsedRealtime() - ageMs, label, true)
    }

    private fun id(c: Context, name: String) = c.resources.getIdentifier(name, "id", c.packageName)

    private fun RemoteViews.fillBlocks(
        c: Context, prefix: String, n: Int, pct: Float, passedFrac: Float, color: Int, pal: Palette
    ) {
        for (i in 0 until n) {
            val used = ((pct / 100f) * n - i).coerceIn(0f, 1f)
            val passed = (passedFrac * n - i).coerceIn(0f, 1f)
            val t = id(c, "${prefix}_${i}_t")
            val u = id(c, "${prefix}_${i}_u")
            setProgressBar(t, 100, (passed * 100).roundToInt(), false)
            setProgressBar(u, 100, (used * 100).roundToInt(), false)
            if (Build.VERSION.SDK_INT >= 31) {
                setColorStateList(t, "setProgressTintList", ColorStateList.valueOf(pal.passed))
                setColorStateList(t, "setProgressBackgroundTintList", ColorStateList.valueOf(pal.track))
                setColorStateList(u, "setProgressTintList", ColorStateList.valueOf(color))
            }
        }
    }

    fun update(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        val s = UsageRepo.load(c)
        if (!shouldShow(c, s) || !canPost(c)) {
            nm.cancel(ID)
            Redraw.cancel(c)
            return
        }

        val now = System.currentTimeMillis()
        val pal = palette(c)
        val five = s.fivePct ?: 0f
        val seven = s.sevenPct ?: 0f
        val fiveElapsed = elapsed(s.fiveReset, Insights.FIVE_HOURS, now)
        val sevenElapsed = elapsed(s.sevenReset, Insights.SEVEN_DAYS, now)
        val pace = Insights.paceLines(s)
        val paceColor = pal.forPct(five).takeIf { five >= 50f } ?: pal.text

        val collapsed = RemoteViews(c.packageName, R.layout.notif_collapsed).apply {
            fillBlocks(c, "c5", 5, five, fiveElapsed, pal.forPct(five), pal)
            fillBlocks(c, "c7", 7, seven, sevenElapsed, pal.forPct(seven), pal)
            setTextViewText(R.id.c5_pct, Format.pct(s.fivePct))
            setTextColor(R.id.c5_pct, pal.textForPct(five))
            setTextViewText(R.id.c7_pct, Format.pct(s.sevenPct))
            setTextColor(R.id.c7_pct, pal.textForPct(seven))
            setTextViewText(R.id.c_pace, pace.firstOrNull().orEmpty())
            setTextColor(R.id.c_pace, paceColor)
            setViewVisibility(R.id.c_pace, if (pace.isEmpty()) View.INVISIBLE else View.VISIBLE)
            setAge(R.id.c_age, s, now)
        }

        val expanded = RemoteViews(c.packageName, R.layout.notif_expanded).apply {
            fillBlocks(c, "e5", 5, five, fiveElapsed, pal.forPct(five), pal)
            fillBlocks(c, "e7", 7, seven, sevenElapsed, pal.forPct(seven), pal)
            setTextViewText(R.id.e5_pct, Format.pct(s.fivePct))
            setTextColor(R.id.e5_pct, pal.textForPct(five))
            setTextViewText(R.id.e7_pct, Format.pct(s.sevenPct))
            setTextColor(R.id.e7_pct, pal.textForPct(seven))

            // Live countdown, drawn by the system: no refreshes needed.
            val fiveReset = Insights.parse(s.fiveReset)
            if (fiveReset != null && fiveReset > now) {
                setChronometer(R.id.e5_timer, SystemClock.elapsedRealtime() + (fiveReset - now), null, true)
                setChronometerCountDown(R.id.e5_timer, true)
            } else {
                setChronometer(R.id.e5_timer, SystemClock.elapsedRealtime(), "—", false)
            }
            setTextViewText(R.id.e7_reset, "resets " + Format.countdown(Insights.parse(s.sevenReset), now))

            setTextViewText(R.id.e_pace, pace.joinToString("\n"))
            setTextColor(R.id.e_pace, paceColor)
            setViewVisibility(R.id.e_pace, if (pace.isEmpty()) View.GONE else View.VISIBLE)
            setAge(R.id.e_age, s, now)
        }

        val refresh = PendingIntent.getBroadcast(
            c, 1,
            Intent(c, TriggerReceiver::class.java).putExtra(TriggerReceiver.EXTRA_SOURCE, "notification"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )

        // Smart mode: an alert nobody acted on clears itself when the 5h window resets
        // (reposts keep the same end time, so redraws don't extend it).
        val timeout = Insights.parse(s.fiveReset)?.let { it - now }?.takeIf { it > 60_000L } ?: 2 * 3_600_000L

        val builder = Notification.Builder(c, CHANNEL)
            .setSmallIcon(smallIcon(c, s))
            // Fallbacks for surfaces that don't show custom views (lock screen, watches).
            .setContentTitle("5h ${Format.pct(s.fivePct)} · 7d ${Format.pct(s.sevenPct)}")
            .setContentText(pace.firstOrNull() ?: "5h resets ${Format.countdown(Insights.parse(s.fiveReset), now)}")
            .setSubText(if (UsageRepo.refreshing) "Updating…" else s.status.ifEmpty { null })
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(c, R.drawable.ic_tile), "Refresh", refresh
                ).build()
            )
            .setColor(pal.forPct(maxOf(five, seven)))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(Prefs.notifMode(c) == Prefs.NotifMode.ALWAYS)
            .setCategory(Notification.CATEGORY_STATUS)
        val ongoing = Prefs.notifMode(c) == Prefs.NotifMode.ALWAYS
        if (nativeStyle(c)) {
            applyNative(builder, s, pal, five, fiveElapsed, ongoing)
            // No custom views in the native style, so the age lives in the header:
            // "Claude Usage · Checked · 05:23" (the system timer follows the sub-text).
            builder.setWhen(s.updatedAt).setUsesChronometer(true).setShowWhen(true)
            builder.setSubText(if (UsageRepo.refreshing) "Updating…" else if (s.status.isEmpty()) "Checked" else "${s.status} · checked")
        } else {
            builder.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(collapsed)
                .setCustomBigContentView(expanded)
        }
        if (Prefs.notifMode(c) == Prefs.NotifMode.SMART) builder.setTimeoutAfter(timeout)
        nm.notify(ID, builder.build())
        Redraw.schedule(c, s, now)
    }

    fun nativeStyle(c: Context) =
        Build.VERSION.SDK_INT >= 36 && Prefs.notifStyle(c) == Prefs.NotifStyle.NATIVE

    /**
     * Android 16 ProgressStyle: one native bar for the 5h window, split into accent/amber/red
     * zones, with a marker for how much of the window has passed. Weekly usage goes in the title.
     * Ongoing + no custom views makes it eligible for promotion to a status-bar chip (the OEM decides).
     */
    private fun applyNative(
        b: Notification.Builder, s: UsageRepo.Snapshot, pal: Palette, five: Float, fiveElapsed: Float, ongoing: Boolean
    ) {
        val style = Notification.ProgressStyle()
            .setProgress(five.roundToInt().coerceIn(0, 100))
            .setProgressSegments(
                listOf(
                    Notification.ProgressStyle.Segment(50).setColor(pal.accent),
                    Notification.ProgressStyle.Segment(30).setColor(pal.amber),
                    Notification.ProgressStyle.Segment(20).setColor(pal.red),
                )
            )
        val mark = (fiveElapsed * 100).roundToInt()
        if (mark in 1..99) {
            style.setProgressPoints(listOf(Notification.ProgressStyle.Point(mark).setColor(pal.passed)))
        }
        b.setStyle(style)
        if (ongoing) b.addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        b.setShortCriticalText(Format.pct(s.fivePct))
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

    /**
     * Redraw (no network) at the next block boundary: the next hour mark of the 5h window or
     * day mark of the weekly one. Inexact and non-waking, so it costs nothing while the screen is off.
     */
    object Redraw {
        fun schedule(c: Context, s: UsageRepo.Snapshot, now: Long) {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            val next = listOfNotNull(
                nextBoundary(Insights.parse(s.fiveReset), Insights.FIVE_HOURS, 5, now),
                nextBoundary(Insights.parse(s.sevenReset), Insights.SEVEN_DAYS, 7, now),
            ).minOrNull()
            if (next == null) {
                am.cancel(pending(c))
                return
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC, next + 5_000L, pending(c))
        }

        fun cancel(c: Context) {
            c.getSystemService(AlarmManager::class.java)?.cancel(pending(c))
        }

        private fun nextBoundary(reset: Long?, windowMs: Long, blocks: Int, now: Long): Long? {
            if (reset == null || reset <= now) return null
            val start = reset - windowMs
            val step = windowMs / blocks
            val k = ((now - start) / step) + 1
            return (start + k * step).coerceAtMost(reset)
        }

        private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
            c, 3,
            Intent(c, TriggerReceiver::class.java).putExtra(TriggerReceiver.EXTRA_REDRAW, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}
