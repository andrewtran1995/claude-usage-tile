package dev.usagewidget

import android.app.StatusBarManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Detail view + sign-in. Opened from the launcher or by long-pressing the tile. */
class MainActivity : ComponentActivity() {
    private lateinit var details: TextView
    private lateinit var account: TextView
    private lateinit var refreshBtn: Button
    private lateinit var signInBtn: Button
    private lateinit var signOutBtn: Button
    private var finishing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        details = TextView(this).apply { textSize = 18f; setPadding(0, 0, 0, pad) }
        refreshBtn = Button(this).apply { text = "Refresh"; setOnClickListener { refresh() } }
        account = TextView(this).apply { setPadding(0, pad, 0, pad / 2) }
        signInBtn = Button(this).apply {
            text = "Sign in with Claude"
            setOnClickListener {
                Auth.startSignIn(this@MainActivity)
                Toast.makeText(
                    this@MainActivity,
                    "After approving, tap Copy on the code page, then come back here",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        signOutBtn = Button(this).apply {
            text = "Sign out"
            setOnClickListener { Auth.signOut(this@MainActivity); show() }
        }
        val addTileBtn = Button(this).apply {
            text = "Add tile to Quick Settings"
            visibility = if (Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
            setOnClickListener { requestAddTile() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            listOf(details, refreshBtn, addTileBtn, account, signInBtn, signOutBtn).forEach(::addView)
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(column) })
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    // Clipboard is only readable once the window has focus (Android 10+).
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) tryFinishSignInFromClipboard()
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
                refresh()
            }
        }
    }

    private fun refresh() {
        if (!Auth.signedIn(this)) return
        refreshBtn.isEnabled = false
        details.text = "Updating…"
        lifecycleScope.launch {
            UsageRepo.refresh(applicationContext)
            UsageTileService.requestUpdate(applicationContext)
            show()
        }
    }

    private fun show() {
        val signedIn = Auth.signedIn(this)
        val s = UsageRepo.load(this)
        details.text = when {
            s.updatedAt == 0L -> if (signedIn) "Tap Refresh to load." else "Sign in to see usage."
            else -> buildString {
                appendLine("5-hour: ${Format.pct(s.fivePct)}${resetSuffix(s.fiveReset)}")
                appendLine("Weekly: ${Format.pct(s.sevenPct)}${resetSuffix(s.sevenReset)}")
                append(Format.updated(s.updatedAt, s.status))
            }
        }
        account.text = if (signedIn) "Signed in. Stays signed in automatically." else "Not signed in."
        refreshBtn.isEnabled = signedIn && !UsageRepo.refreshing
        signInBtn.visibility = if (signedIn) View.GONE else View.VISIBLE
        signOutBtn.visibility = if (signedIn) View.VISIBLE else View.GONE
    }

    private fun resetSuffix(iso: String?) = Format.reset(iso).let { if (it.isEmpty()) "" else "  (resets $it)" }

    private fun requestAddTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java)?.requestAddTileService(
            ComponentName(this, UsageTileService::class.java),
            "Claude usage",
            Icon.createWithResource(this, R.drawable.ic_tile),
            mainExecutor
        ) { /* result code; nothing to do */ }
    }
}
