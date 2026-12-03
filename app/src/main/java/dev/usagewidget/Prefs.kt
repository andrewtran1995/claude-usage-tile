package dev.usagewidget

import android.content.Context

/** User-tunable options. Everything here is read at trigger time, so changes apply immediately. */
object Prefs {
    enum class NotifMode { OFF, SMART, ALWAYS }
    enum class NotifStyle { BLOCKS, NATIVE }

    const val THRESHOLD = "threshold"            // smart mode: show at/above this %
    const val STATUS_NUMBER = "status_number"    // draw 5h % as the status-bar icon
    const val SHADE = "trigger_shade"            // refresh when the shade opens (tile visible)
    const val SHADE_AGE = "trigger_shade_age"    // ...only if data is older than N min
    const val RESET_ALARM = "trigger_reset"      // refresh right after a window resets
    const val UNLOCK = "trigger_unlock"          // refresh on unlock (process must be alive)
    const val UNLOCK_AGE = "trigger_unlock_age"
    const val CLAUDE_GATE = "gate_claude"        // auto triggers only if Claude app used recently
    const val CLAUDE_GATE_MIN = "gate_claude_min"

    private val defaults: Map<String, Any> = mapOf(
        THRESHOLD to 70,
        STATUS_NUMBER to true,
        SHADE to true,
        SHADE_AGE to 5,
        RESET_ALARM to true,
        UNLOCK to false,
        UNLOCK_AGE to 15,
        CLAUDE_GATE to false,
        CLAUDE_GATE_MIN to 30,
    )

    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun bool(c: Context, key: String): Boolean = p(c).getBoolean(key, defaults[key] as Boolean)
    fun int(c: Context, key: String): Int = p(c).getInt(key, defaults[key] as Int)
    fun set(c: Context, key: String, v: Boolean) = p(c).edit().putBoolean(key, v).apply()
    fun set(c: Context, key: String, v: Int) = p(c).edit().putInt(key, v).apply()

    fun notifMode(c: Context): NotifMode =
        runCatching { NotifMode.valueOf(p(c).getString("notif_mode", null) ?: "SMART") }
            .getOrDefault(NotifMode.SMART)

    fun setNotifMode(c: Context, m: NotifMode) = p(c).edit().putString("notif_mode", m.name).apply()

    /** BLOCKS = custom time-block layout; NATIVE = Android 16 ProgressStyle (falls back to BLOCKS below API 36). */
    fun notifStyle(c: Context): NotifStyle =
        runCatching { NotifStyle.valueOf(p(c).getString("notif_style", null) ?: "BLOCKS") }
            .getOrDefault(NotifStyle.BLOCKS)

    fun setNotifStyle(c: Context, m: NotifStyle) = p(c).edit().putString("notif_style", m.name).apply()
}
