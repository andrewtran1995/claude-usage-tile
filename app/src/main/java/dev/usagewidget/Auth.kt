package dev.usagewidget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Sign-in via the same OAuth flow Claude Code uses (PKCE, "copy this code" page).
 * Unofficial: endpoints and client ID are Claude Code's and may change.
 */
object Auth {
    // Matches Claude Code 2.1.332 (CLAUDE_AI_AUTHORIZE_URL); the old claude.ai/oauth/authorize is rejected.
    private const val AUTHORIZE_URL = "https://claude.com/cai/oauth/authorize"
    private const val TOKEN_URL = "https://platform.claude.com/v1/oauth/token"
    private const val REDIRECT_URI = "https://platform.claude.com/oauth/code/callback"
    private const val CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e" // Claude Code's public client
    // Claude Code 2.1.332's scope set, in its order. The authorize page rejects other sets
    // ("invalid request format"). Only user:profile is actually used (for the usage endpoint).
    private const val SCOPES = "org:create_api_key user:profile user:inference user:sessions:claude_code " +
        "user:mcp_servers user:file_upload user:plugins user:privacy_consents:write"
    private const val EARLY_MS = 2 * 60_000L

    private val lock = Mutex()

    data class Creds(val access: String, val refresh: String?, val expiresAt: Long)

    sealed class Token {
        data class Ok(val value: String) : Token()
        data class Problem(val reason: String) : Token()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("auth", Context.MODE_PRIVATE)

    fun load(c: Context): Creds? {
        val p = prefs(c)
        val access = p.getString("access", null)?.takeIf { it.isNotBlank() } ?: return null
        return Creds(access, p.getString("refresh", null), p.getLong("expires_at", 0L))
    }

    fun signedIn(c: Context) = load(c) != null

    fun signOut(c: Context) {
        prefs(c).edit().clear().commit()
    }

    // commit(), not apply(): refresh tokens rotate, so the new one must be on disk before use.
    private fun save(c: Context, cr: Creds) {
        prefs(c).edit()
            .putString("access", cr.access)
            .putString("refresh", cr.refresh)
            .putLong("expires_at", cr.expiresAt)
            .remove("pkce_verifier").remove("pkce_state")
            .commit()
    }

    // ---------- Sign-in ----------

    /** Opens the browser to sign in. Returns the state, used to recognize the copied code. */
    fun startSignIn(c: Context): String {
        val verifier = randomUrlSafe(32)
        val state = randomUrlSafe(32) // 43 chars, same as Claude Code
        prefs(c).edit().putString("pkce_verifier", verifier).putString("pkce_state", state).commit()

        val url = Uri.parse(AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("code", "true")
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge", sha256UrlSafe(verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .build()
        c.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return state
    }

    fun pendingState(c: Context): String? = prefs(c).getString("pkce_state", null)

    /** True if [text] looks like the "code#state" string for the sign-in we started. */
    fun matchesPending(c: Context, text: String): Boolean {
        val state = pendingState(c) ?: return false
        val parts = text.trim().split("#")
        return parts.size == 2 && parts[1] == state && parts[0].isNotBlank()
    }

    /** Exchanges the pasted "code#state" for tokens. Returns null on success, else a reason. */
    suspend fun finishSignIn(c: Context, pasted: String): String? = lock.withLock {
        val verifier = prefs(c).getString("pkce_verifier", null) ?: return@withLock "Start sign-in first"
        val expected = prefs(c).getString("pkce_state", null)
        val parts = pasted.trim().split("#")
        val code = parts[0]
        val state = parts.getOrNull(1) ?: expected
        if (code.isBlank()) return@withLock "No code"
        if (expected != null && state != expected) return@withLock "Code is from a different sign-in"

        val body = JSONObject()
            .put("grant_type", "authorization_code")
            .put("code", code)
            .put("redirect_uri", REDIRECT_URI)
            .put("client_id", CLIENT_ID)
            .put("code_verifier", verifier)
            .put("state", state)
        when (val r = postToken(body)) {
            is TokenResponse.Ok -> { save(c, r.creds(null)); null }
            is TokenResponse.Err -> r.reason
        }
    }

    // ---------- Access token with auto-refresh ----------

    suspend fun accessToken(c: Context, forceRefresh: Boolean = false): Token = lock.withLock {
        val cr = load(c) ?: return@withLock Token.Problem("not signed in")
        val fresh = cr.expiresAt - System.currentTimeMillis() > EARLY_MS
        if (fresh && !forceRefresh) return@withLock Token.Ok(cr.access)
        val rt = cr.refresh ?: return@withLock Token.Problem("signed out, sign in again")

        val body = JSONObject()
            .put("grant_type", "refresh_token")
            .put("refresh_token", rt)
            .put("client_id", CLIENT_ID)
        when (val r = postToken(body)) {
            is TokenResponse.Ok -> {
                val next = r.creds(rt)
                save(c, next)
                Token.Ok(next.access)
            }
            is TokenResponse.Err ->
                Token.Problem(if (r.code == 400 || r.code == 401) "signed out, sign in again" else r.reason)
        }
    }

    // ---------- HTTP ----------

    private sealed class TokenResponse {
        data class Ok(val json: JSONObject) : TokenResponse() {
            fun creds(previousRefresh: String?) = Creds(
                access = json.getString("access_token"),
                // Refresh tokens rotate; keep the old one only if no new one came back.
                refresh = json.optString("refresh_token").ifBlank { previousRefresh },
                expiresAt = System.currentTimeMillis() + json.optLong("expires_in", 3600L) * 1000
            )
        }
        data class Err(val code: Int, val reason: String) : TokenResponse()
    }

    private suspend fun postToken(body: JSONObject): TokenResponse = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(TOKEN_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = conn.responseCode
                if (code == 200) {
                    TokenResponse.Ok(JSONObject(conn.inputStream.bufferedReader().use { it.readText() }))
                } else {
                    // Surface the server's message so failures are diagnosable from the phone.
                    val detail = runCatching {
                        val raw = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val j = JSONObject(raw)
                        j.optString("error_description").ifBlank {
                            j.optJSONObject("error")?.optString("message").orEmpty()
                        }.ifBlank { j.optString("error") }
                    }.getOrDefault("")
                    TokenResponse.Err(code, "sign-in failed (HTTP $code)" + if (detail.isNotBlank()) ": $detail" else "")
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            TokenResponse.Err(0, "network error: ${e.javaClass.simpleName}")
        }
    }

    private fun randomUrlSafe(bytes: Int): String {
        val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun sha256UrlSafe(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        return Base64.encodeToString(d, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
