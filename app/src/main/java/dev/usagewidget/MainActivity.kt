package dev.usagewidget

import android.Manifest
import android.app.StatusBarManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.launch
import com.google.android.material.R as M

/** Usage, notification + trigger options, trigger log, and sign-in. Material 3, dynamic color. */
class MainActivity : AppCompatActivity() {
    private lateinit var updated: TextView
    private lateinit var fiveRow: UsageRow
    private lateinit var sevenRow: UsageRow
    private lateinit var pace: TextView
    private lateinit var refreshBtn: MaterialButton
    private lateinit var usageAccessBtn: MaterialButton
    private lateinit var logView: TextView
    private lateinit var account: TextView
    private lateinit var signInBtn: MaterialButton
    private lateinit var signOutBtn: MaterialButton
    private var finishing = false

    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { settingsChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
        }

        // ---------- Header ----------
        col.addView(text("Claude Usage", M.style.TextAppearance_Material3_HeadlineMedium))
        updated = text("", M.style.TextAppearance_Material3_BodyMedium, secondary = true).also {
            it.setPadding(0, px(2), 0, px(16))
        }
        col.addView(updated)

        // ---------- Usage ----------
        fiveRow = UsageRow("5-hour")
        sevenRow = UsageRow("Weekly")
        pace = text("", M.style.TextAppearance_Material3_BodyMedium).apply { visibility = View.GONE }
        refreshBtn = filledButton("Refresh") { refresh() }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(8), 0, 0)
            addView(refreshBtn)
            if (Build.VERSION.SDK_INT >= 33) {
                addView(tonalButton("Add tile") { requestAddTile() }, marginStart(px(8)))
            }
        }
        col.addView(card(fiveRow.view, space(16), sevenRow.view, space(8), pace, actions))

        // ---------- Notification ----------
        val modes = MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val modeIds = Prefs.NotifMode.values().associateWith { View.generateViewId() }
        for (m in Prefs.NotifMode.values()) {
            modes.addView(
                MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply {
                    id = modeIds.getValue(m)
                    text = when (m) {
                        Prefs.NotifMode.OFF -> "Off"
                        Prefs.NotifMode.SMART -> "Smart"
                        Prefs.NotifMode.ALWAYS -> "Always"
                    }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        modes.check(modeIds.getValue(Prefs.notifMode(this)))
        modes.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val m = modeIds.entries.first { it.value == checkedId }.key
            Prefs.setNotifMode(this, m)
            askNotifPermissionIfNeeded()
            settingsChanged()
        }
        val styles = MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val styleIds = Prefs.NotifStyle.values().associateWith { View.generateViewId() }
        for (st in Prefs.NotifStyle.values()) {
            styles.addView(
                MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply {
                    id = styleIds.getValue(st)
                    text = if (st == Prefs.NotifStyle.BLOCKS) "Time blocks" else "Native bar"
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        styles.check(styleIds.getValue(Prefs.notifStyle(this)))
        styles.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            Prefs.setNotifStyle(this, styleIds.entries.first { it.value == checkedId }.key)
            settingsChanged()
        }
        val styleViews = if (Build.VERSION.SDK_INT >= 36) {
            arrayOf(
                space(8), styles,
                hint("Native bar uses Android 16's progress style (5h only; weekly is in the title).")
            )
        } else emptyArray()

        col.addView(sectionTitle("Notification"))
        col.addView(card(
            modes,
            *styleViews,
            hint("Smart shows it only when you're near a limit or on pace to hit one."),
            numberRow("Smart threshold", "%", Prefs.THRESHOLD),
            switchRow("Usage % in the status bar", null, Prefs.STATUS_NUMBER),
        ))

        // ---------- Triggers ----------
        usageAccessBtn = tonalButton("Grant usage access") {
            startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        col.addView(sectionTitle("Auto-refresh"))
        col.addView(card(
            hint("Tapping the tile or Refresh always works. Each trigger makes at most one request."),
            switchRow("When I open the shade", "Needs the tile visible in Quick Settings", Prefs.SHADE),
            numberRow("If last try was over", "min ago", Prefs.SHADE_AGE),
            divider(),
            switchRow("Right after a limit resets", "One alarm that doesn't wake the phone", Prefs.RESET_ALARM),
            divider(),
            switchRow("When I unlock", "Only while the app is still in memory", Prefs.UNLOCK),
            numberRow("If last try was over", "min ago", Prefs.UNLOCK_AGE),
            divider(),
            switchRow("Only if I used Claude recently", "Applies to the automatic triggers above", Prefs.CLAUDE_GATE),
            numberRow("Used within the last", "min", Prefs.CLAUDE_GATE_MIN),
            usageAccessBtn,
        ))

        // ---------- Log ----------
        logView = text("", M.style.TextAppearance_Material3_BodySmall).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.25f)
        }
        col.addView(sectionTitle("Trigger log"))
        col.addView(card(logView, textButton("Clear log") { EventLog.clear(this); show() }))

        // ---------- Account ----------
        account = text("", M.style.TextAppearance_Material3_BodyMedium)
        signInBtn = filledButton("Sign in with Claude") {
            Auth.startSignIn(this)
            Toast.makeText(this, "After approving, tap Copy on the code page, then come back here", Toast.LENGTH_LONG).show()
        }
        signOutBtn = textButton("Sign out") { Auth.signOut(this); settingsChanged() }
        col.addView(sectionTitle("Account"))
        col.addView(card(account, signInBtn, signOutBtn))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(col)
        }
        // Edge-to-edge: pad content clear of the status and navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            col.setPadding(px(16) + b.left, px(24) + b.top, px(16) + b.right, px(32) + b.bottom)
            insets
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    // Clipboard is only readable once the window has focus (Android 10+).
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            tryFinishSignInFromClipboard()
            show()
        }
    }

    private fun tryFinishSignInFromClipboard() {
        if (finishing || Auth.pendingState(this) == null) return
        val clip = getSystemService(ClipboardManager::class.java)?.primaryClip ?: return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        if (!Auth.matchesPending(this, text)) return

        finishing = true
        account.text = "Finishing sign-in…"
        lifecycleScope.launch {
            val problem = Auth.finishSignIn(applicationContext, text)
            finishing = false
            if (problem != null) {
                Toast.makeText(this@MainActivity, problem, Toast.LENGTH_LONG).show()
                show()
            } else {
                askNotifPermissionIfNeeded()
                refresh()
            }
        }
    }

    private fun refresh() {
        if (!Auth.signedIn(this)) return
        refreshBtn.isEnabled = false
        refreshBtn.text = "Updating…"
        lifecycleScope.launch {
            UsageRepo.refreshAndPublish(applicationContext, "app button")
            show()
        }
    }

    private fun settingsChanged() {
        Notifier.update(this)
        ResetAlarm.schedule(this)
        UnlockWatcher.apply(this)
        show()
    }

    private fun show() {
        val signedIn = Auth.signedIn(this)
        val s = UsageRepo.load(this)
        val now = System.currentTimeMillis()

        updated.text = when {
            !signedIn -> "Not signed in"
            s.updatedAt == 0L -> "No data yet. Tap Refresh."
            else -> Format.updated(s.updatedAt, s.status)
        }
        fiveRow.bind(s.fivePct, s.fiveReset, Insights.FIVE_HOURS, 5, now)
        sevenRow.bind(s.sevenPct, s.sevenReset, Insights.SEVEN_DAYS, 7, now)
        val lines = Insights.paceLines(s)
        pace.text = lines.joinToString("\n")
        pace.setTextColor(statusColor(s.fivePct ?: 0f, MaterialColors.getColor(pace, M.attr.colorOnSurface)))
        pace.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE

        refreshBtn.isEnabled = signedIn && !UsageRepo.refreshing
        refreshBtn.text = if (UsageRepo.refreshing) "Updating…" else "Refresh"
        usageAccessBtn.visibility =
            if (Prefs.bool(this, Prefs.CLAUDE_GATE) && !ClaudeUse.hasAccess(this)) View.VISIBLE else View.GONE
        logView.text = EventLog.list(this).joinToString("\n").ifEmpty { "Nothing yet." }
        account.text = if (signedIn) "Signed in. Stays signed in automatically." else "Not signed in."
        signInBtn.visibility = if (signedIn) View.GONE else View.VISIBLE
        signOutBtn.visibility = if (signedIn) View.VISIBLE else View.GONE
    }

    private fun askNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            Prefs.notifMode(this) != Prefs.NotifMode.OFF &&
            !Notifier.canPost(this)
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestAddTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java)?.requestAddTileService(
            ComponentName(this, UsageTileService::class.java),
            "Claude usage",
            Icon.createWithResource(this, R.drawable.ic_tile),
            mainExecutor
        ) { /* result code; nothing to do */ }
    }

    // ---------- Status colors (match the notification) ----------

    private val night get() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun statusColor(pct: Float, normal: Int): Int = when {
        pct >= 80f -> if (night) 0xFFFF6B6B.toInt() else 0xFFC8262C.toInt()
        pct >= 50f -> if (night) 0xFFF0B44C.toInt() else 0xFFA86A00.toInt()
        else -> normal
    }

    /** One window: label, percentage, reset countdown, and time blocks. */
    private inner class UsageRow(label: String) {
        private val pct = text("–", M.style.TextAppearance_Material3_TitleLarge).apply { setTypeface(typeface, Typeface.BOLD) }
        private val reset = text("", M.style.TextAppearance_Material3_BodySmall, secondary = true)
        private val blocks = TimeBlocksView(this@MainActivity)
        val view: View = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                addView(text(label, M.style.TextAppearance_Material3_TitleMedium), marginEnd(px(8)))
                addView(pct, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(reset)
            })
            addView(blocks, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(8)
            })
        }

        fun bind(p: Float?, resetIso: String?, windowMs: Long, n: Int, now: Long) {
            val v = p ?: 0f
            val primary = MaterialColors.getColor(blocks, M.attr.colorPrimary)
            val onSurface = MaterialColors.getColor(blocks, M.attr.colorOnSurface)
            val track = MaterialColors.getColor(blocks, M.attr.colorSurfaceContainerHighest)
            val passed = MaterialColors.getColor(blocks, M.attr.colorOutlineVariant)
            pct.text = Format.pct(p)
            pct.setTextColor(statusColor(v, onSurface))
            val resetMs = Insights.parse(resetIso)
            reset.text = if (resetMs == null) "" else "resets " + Format.countdown(resetMs, now)
            val elapsed = if (resetMs == null) 0f
            else ((now - (resetMs - windowMs)).toFloat() / windowMs).coerceIn(0f, 1f)
            blocks.set(n, v, elapsed, statusColor(v, primary), passed, track)
        }
    }

    // ---------- View helpers ----------

    private fun text(s: String, appearance: Int, secondary: Boolean = false) = TextView(this).apply {
        text = s
        setTextAppearance(appearance)
        if (secondary) setTextColor(MaterialColors.getColor(this, M.attr.colorOnSurfaceVariant))
    }

    private fun hint(s: String) = text(s, M.style.TextAppearance_Material3_BodySmall, secondary = true).apply {
        setPadding(0, px(8), 0, px(4))
    }

    private fun sectionTitle(s: String) = text(s, M.style.TextAppearance_Material3_TitleSmall).apply {
        setTextColor(MaterialColors.getColor(this, M.attr.colorPrimary))
        setPadding(px(4), px(24), 0, px(8))
    }

    private fun space(h: Int) = View(this).apply { minimumHeight = px(h) }

    private fun divider() = View(this).apply {
        setBackgroundColor(MaterialColors.getColor(this, M.attr.colorOutlineVariant))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)).apply {
            topMargin = px(8); bottomMargin = px(8)
        }
    }

    private fun card(vararg children: View) = MaterialCardView(this, null, M.attr.materialCardViewFilledStyle).apply {
        radius = 24 * dp
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(16), px(20), px(16))
            children.forEach { addView(it) }
        })
    }

    private fun filledButton(label: String, onClick: () -> Unit) =
        MaterialButton(this).apply { text = label; setOnClickListener { onClick() } }

    private fun tonalButton(label: String, onClick: () -> Unit) =
        MaterialButton(ContextThemeWrapper(this, R.style.ThemeOverlay_UsageWidget_Tonal)).apply { text = label; setOnClickListener { onClick() } }

    private fun textButton(label: String, onClick: () -> Unit) =
        MaterialButton(this, null, M.attr.borderlessButtonStyle).apply { text = label; setOnClickListener { onClick() } }

    private fun switchRow(title: String, subtitle: String?, key: String): View {
        val sw = MaterialSwitch(this).apply {
            isChecked = Prefs.bool(this@MainActivity, key)
            setOnCheckedChangeListener { _, v ->
                Prefs.set(this@MainActivity, key, v)
                settingsChanged()
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, M.style.TextAppearance_Material3_BodyLarge))
                if (subtitle != null) addView(text(subtitle, M.style.TextAppearance_Material3_BodySmall, secondary = true))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
    }

    private fun numberRow(label: String, suffix: String, key: String): View {
        val field = TextInputLayout(this, null, M.attr.textInputOutlinedDenseStyle).apply {
            suffixText = suffix
            addView(TextInputEditText(context).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(Prefs.int(this@MainActivity, key).toString())
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        val v = s?.toString()?.toIntOrNull() ?: return
                        Prefs.set(this@MainActivity, key, v.coerceIn(0, 100_000))
                        settingsChanged()
                    }
                })
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(4), 0, px(4))
            addView(text(label, M.style.TextAppearance_Material3_BodyMedium, secondary = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(field, LinearLayout.LayoutParams(px(128), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun marginStart(m: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { marginStart = m }

    private fun marginEnd(m: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { marginEnd = m }
}
