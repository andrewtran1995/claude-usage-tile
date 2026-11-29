package dev.usagewidget

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Calls the undocumented endpoint Claude Code uses. It can change or break without notice. */
object UsageApi {
    private const val URL_USAGE = "https://api.anthropic.com/api/oauth/usage"

    data class Window(val pct: Double, val resetsAt: String?)
    data class Usage(val fiveHour: Window?, val sevenDay: Window?)

    sealed class Result {
        data class Ok(val usage: Usage) : Result()
        data class Rejected(val code: Int) : Result()
        data class Failed(val reason: String) : Result()
    }

    suspend fun fetch(token: String): Result = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(URL_USAGE).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("anthropic-beta", "oauth-2025-04-20")
                setRequestProperty("Accept", "application/json")
            }
            try {
                when (val code = conn.responseCode) {
                    200 -> {
                        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                        Result.Ok(Usage(window(json, "five_hour"), window(json, "seven_day")))
                    }
                    401, 403 -> Result.Rejected(code)
                    else -> Result.Failed("HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.Failed(e.javaClass.simpleName)
        }
    }

    private fun window(json: JSONObject, key: String): Window? {
        if (json.isNull(key)) return null
        val o = json.optJSONObject(key) ?: return null
        val reset = if (o.isNull("resets_at")) null else o.optString("resets_at").ifBlank { null }
        return Window(o.optDouble("utilization", 0.0), reset)
    }
}
