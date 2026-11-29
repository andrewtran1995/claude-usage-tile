package dev.usagewidget

import android.Manifest
import android.app.StatusBarManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Details, notification + trigger options, trigger log, and sign-in. */
class MainActivity : ComponentActivity() {
    private lateinit var details: TextView
    private lateinit var refreshBtn: Button
    private lateinit var usageAccessBtn: Button
    private lateinit var logView: TextView
    private lateinit var account: TextView
    private lateinit var signInBtn: Button
    private lateinit var signOutBtn: Button
    private var finishing = false
    private val pad by lazy { (16 * resources.displayMetrics.density).toInt() }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { settingsChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad * 2)
        }

        // --- Usage ---
        details = TextView(this).apply { textSize = 17f }
        refreshBtn = button("Refresh") { refresh() }
        col.addViews(details, refreshBtn)
        if (Build.VERSION.SDK_INT >= 33) col.addView(button("Add tile to Quick Settings") { requestAddTile() })

        // --- Notification ---
        col.addView(header("Notification"))
        val modes = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val current = Prefs.notifMode(this)
        for (m in Prefs.NotifMode.values()) {
            modes.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = when (m) {
                    Prefs.NotifMode.OFF -> "Off (tile only)"
                    Prefs.NotifMode.SMART -> "Smart: only when near a limit or on pace to hit one"
                    Prefs.NotifMode.ALWAYS -> "Always"
                }
                isChecked = m == current
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        Prefs.setNotifMode(this@MainActivity, m)
                        askNotifPermissionIfNeeded()
                        settingsChanged()
                    }
                }
            })
        }
        col.addViews(
            modes,
            numberRow("Smart: show at or above (%)", Prefs.THRESHOLD),
            switchRow("Show 5h % as the status-bar icon", Prefs.STATUS_NUMBER),
        )

        // --- Triggers ---
        col.addView(header("Auto-refresh triggers"))
        col.addView(note("Tapping the tile or the notification's Refresh always works. Each trigger below makes at most one request when it fires."))
        usageAccessBtn = button("Grant usage access") {
            startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        col.addViews(
            switchRow("When I open the shade (tile must be visible there)", Prefs.SHADE),
            numberRow("   …if the last try was over (min) ago", Prefs.SHADE_AGE),
            switchRow("Right after a limit resets", Prefs.RESET_ALARM),
            switchRow("When I unlock (only while the app is in memory)", Prefs.UNLOCK),
            numberRow("   …if the last try was over (min) ago", Prefs.UNLOCK_AGE),
            switchRow("Only if I used the Claude app recently", Prefs.CLAUDE_GATE),
            numberRow("   …within the last (min)", Prefs.CLAUDE_GATE_MIN),
            usageAccessBtn,
        )

        // --- Log ---
        col.addView(header("Trigger log"))
        logView = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f }
        col.addViews(logView, button("Clear log") { EventLog.clear(this); show() })

        // --- Account ---
        col.addView(header("Account"))
        account = TextView(this)
        signInBtn = button("Sign in with Claude") {
            Auth.startSignIn(this)
            Toast.makeText(this, "After approving, tap Copy on the code page, then come back here", Toast.LENGTH_LONG).show()
        }
        signOutBtn = button("Sign out") { Auth.signOut(this); settingsChanged() }
        col.addViews(account, signInBtn, signOutBtn)

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(col) })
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
            show() // e.g. coming back from the usage-access settings screen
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
        details.text = "Updating…"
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
        details.text = when {
            s.updatedAt == 0L -> if (signedIn) "Tap Refresh to load." else "Sign in to see usage."
            else -> buildString {
                appendLine("5-hour: ${Format.pct(s.fivePct)}${resetSuffix(s.fiveReset)}")
                appendLine("Weekly: ${Format.pct(s.sevenPct)}${resetSuffix(s.sevenReset)}")
                Insights.paceLines(s).forEach { appendLine(it) }
                append(Format.updated(s.updatedAt, s.status))
            }
        }
        refreshBtn.isEnabled = signedIn && !UsageRepo.refreshing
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

    // ---------- tiny view helpers ----------

    private fun resetSuffix(iso: String?) = Format.reset(iso).let { if (it.isEmpty()) "" else "  (resets $it)" }

    private fun LinearLayout.addViews(vararg views: View) = views.forEach { addView(it) }

    private fun button(label: String, onClick: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { onClick() } }

    private fun header(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, pad * 3 / 2, 0, pad / 4)
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        alpha = 0.75f
        setPadding(0, 0, 0, pad / 2)
    }

    @Suppress("DEPRECATION") // Switch is fine without AppCompat
    private fun switchRow(label: String, key: String) = Switch(this).apply {
        text = label
        isChecked = Prefs.bool(this@MainActivity, key)
        setPadding(0, pad / 4, 0, pad / 4)
        setOnCheckedChangeListener { _, v ->
            Prefs.set(this@MainActivity, key, v)
            settingsChanged()
        }
    }

    private fun numberRow(label: String, key: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(this@MainActivity).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(EditText(this@MainActivity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(Prefs.int(this@MainActivity, key).toString())
            minEms = 3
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
}
