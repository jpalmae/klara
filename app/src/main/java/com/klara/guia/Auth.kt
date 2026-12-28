package com.klara.guia

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class DeviceLoginState(
    val active: Boolean = false,
    val provider: String = "",
    val userCode: String = "",
    val url: String = "",
    val error: String? = null,
    val done: Boolean = false,
)

internal data class HttpResp(val code: Int, val body: String)

internal fun httpPost(
    url: String,
    contentType: String,
    body: ByteArray,
    headers: Map<String, String> = emptyMap(),
    readTimeoutMs: Int = 25_000,
): HttpResp {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 10_000
        readTimeout = readTimeoutMs
        doOutput = true
        setRequestProperty("Content-Type", contentType)
        setRequestProperty("Accept", "application/json")
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    try {
        conn.outputStream.use { it.write(body) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        return HttpResp(code, text)
    } finally {
        conn.disconnect()
    }
}

internal fun postForm(url: String, fields: Map<String, String>, headers: Map<String, String> = emptyMap()): HttpResp {
    val body = fields.entries.joinToString("&") { (k, v) ->
        URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
    }
    return httpPost(url, "application/x-www-form-urlencoded", body.toByteArray(Charsets.UTF_8), headers)
}

internal fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): HttpResp =
    httpPost(url, "application/json", json.toByteArray(Charsets.UTF_8), headers)

/**
 * Nous Portal OAuth (device-code flow, same public client Hermes uses).
 * Tokens are stored in [Prefs]; [accessToken] refreshes them when needed.
 */
class NousAuth(private val prefs: Prefs) {
    data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val expiresIn: Int, val interval: Int)

    suspend fun startDevice(): DeviceCode = withContext(Dispatchers.IO) {
        val r = postForm("$PORTAL/api/oauth/device/code", mapOf("client_id" to CLIENT_ID, "scope" to SCOPE))
        if (r.code !in 200..299) throw IOException("No se pudo iniciar sesión en Nous (HTTP ${r.code})")
        val j = JSONObject(r.body)
        DeviceCode(
            deviceCode = j.getString("device_code"),
            userCode = j.getString("user_code"),
            url = j.optString("verification_uri_complete").ifBlank { j.optString("verification_uri") },
            expiresIn = j.optInt("expires_in", 600),
            interval = j.optInt("interval", 5).coerceAtLeast(2),
        )
    }

    /** Polls until the user approves in the browser. Returns false when cancelled. */
    suspend fun poll(dc: DeviceCode, cancelled: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + dc.expiresIn * 1000L
        var interval = dc.interval
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) return@withContext false
            delay(interval * 1000L)
            if (cancelled()) return@withContext false
            val r = postForm(
                "$PORTAL/api/oauth/token",
                mapOf("grant_type" to DEVICE_GRANT, "client_id" to CLIENT_ID, "device_code" to dc.deviceCode),
            )
            if (r.code in 200..299) {
                saveTokens(r.body)
                return@withContext true
            }
            val err = try {
                JSONObject(r.body).optString("error")
            } catch (_: Exception) {
                ""
            }
            when (err) {
                "authorization_pending" -> Unit
                "slow_down" -> interval += 1
                "access_denied" -> throw IOException("Acceso denegado en Nous")
                "expired_token" -> throw IOException("El código expiró; inténtalo de nuevo")
                else -> throw IOException("Error de inicio de sesión: ${err.ifBlank { "HTTP ${r.code}" }}")
            }
        }
        throw IOException("Tiempo agotado esperando la confirmación")
    }

    private fun saveTokens(body: String) {
        val j = JSONObject(body)
        val access = j.optString("access_token")
        if (access.isBlank()) throw IOException("La respuesta no trae access_token")
        val refresh = j.optString("refresh_token")
        val expiresIn = j.optLong("expires_in", 3600L)
        prefs.nousAccess = access
        if (refresh.isNotBlank()) prefs.nousRefresh = refresh
        prefs.nousExpiresAt = System.currentTimeMillis() + expiresIn * 1000L
    }

    suspend fun accessToken(): String? = withContext(Dispatchers.IO) {
        val access = prefs.nousAccess
        if (access.isNotBlank() && System.currentTimeMillis() < prefs.nousExpiresAt - 60_000) return@withContext access
        val refresh = prefs.nousRefresh
        if (refresh.isBlank()) return@withContext null
        val r = postForm(
            "$PORTAL/api/oauth/token",
            mapOf("grant_type" to "refresh_token", "client_id" to CLIENT_ID),
            mapOf("x-nous-refresh-token" to refresh),
        )
        if (r.code !in 200..299) throw IOException("Tu sesión de Nous expiró (HTTP ${r.code}); vuelve a iniciar sesión")
        saveTokens(r.body)
        prefs.nousAccess
    }

    companion object {
        const val PORTAL = "https://portal.nousresearch.com"
        const val INFERENCE = "https://inference-api.nousresearch.com/v1"
        const val CLIENT_ID = "hermes-cli"
        const val SCOPE = "inference:invoke"
        const val DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"
    }
}

/**
 * OpenAI Codex OAuth ("Cuenta ChatGPT"): same device-code flow the Codex CLI / Hermes use.
 * The access token is a ChatGPT-subscription token and is used against the Codex backend.
 */
class CodexAuth(private val prefs: Prefs) {
    data class DeviceCode(val deviceAuthId: String, val userCode: String, val interval: Int)

    suspend fun startDevice(): DeviceCode = withContext(Dispatchers.IO) {
        val r = postJson(
            "$ISSUER/api/accounts/deviceauth/usercode",
            JSONObject().put("client_id", CLIENT_ID).toString(),
        )
        if (r.code == 429) throw IOException("OpenAI está limitando los intentos de inicio de sesión (HTTP 429); espera un momento")
        if (r.code !in 200..299) throw IOException("No se pudo iniciar sesión con OpenAI (HTTP ${r.code})")
        val j = JSONObject(r.body)
        DeviceCode(
            deviceAuthId = j.getString("device_auth_id"),
            userCode = j.getString("user_code"),
            interval = j.optInt("interval", 5).coerceAtLeast(3),
        )
    }

    suspend fun pollAndExchange(dc: DeviceCode, cancelled: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + 15 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) return@withContext false
            delay(dc.interval * 1000L)
            if (cancelled()) return@withContext false
            val r = postJson(
                "$ISSUER/api/accounts/deviceauth/token",
                JSONObject().put("device_auth_id", dc.deviceAuthId).put("user_code", dc.userCode).toString(),
            )
            if (r.code == 200) {
                val j = JSONObject(r.body)
                val code = j.optString("authorization_code")
                val verifier = j.optString("code_verifier")
                if (code.isBlank() || verifier.isBlank()) throw IOException("Respuesta incompleta de OpenAI")
                val tr = postForm(
                    TOKEN_URL,
                    mapOf(
                        "grant_type" to "authorization_code",
                        "code" to code,
                        "redirect_uri" to "$ISSUER/deviceauth/callback",
                        "client_id" to CLIENT_ID,
                        "code_verifier" to verifier,
                    ),
                )
                if (tr.code !in 200..299) throw IOException("No se pudo obtener el token de OpenAI (HTTP ${tr.code})")
                saveTokens(tr.body)
                return@withContext true
            }
            if (r.code != 403 && r.code != 404) throw IOException("Error esperando la autorización (HTTP ${r.code})")
        }
        throw IOException("Tiempo agotado esperando la confirmación")
    }

    private fun saveTokens(body: String) {
        val j = JSONObject(body)
        val access = j.optString("access_token")
        if (access.isBlank()) throw IOException("La respuesta no trae access_token")
        val refresh = j.optString("refresh_token")
        val expiresIn = j.optLong("expires_in", 3600L)
        prefs.codexAccess = access
        if (refresh.isNotBlank()) prefs.codexRefresh = refresh
        prefs.codexExpiresAt = System.currentTimeMillis() + expiresIn * 1000L
    }

    suspend fun accessToken(): String? = withContext(Dispatchers.IO) {
        val access = prefs.codexAccess
        if (access.isNotBlank() && System.currentTimeMillis() < prefs.codexExpiresAt - 60_000) return@withContext access
        val refresh = prefs.codexRefresh
        if (refresh.isBlank()) return@withContext null
        val r = postForm(
            TOKEN_URL,
            mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to CLIENT_ID),
        )
        if (r.code !in 200..299) throw IOException("Tu sesión de ChatGPT expiró (HTTP ${r.code}); vuelve a iniciar sesión")
        saveTokens(r.body)
        prefs.codexAccess
    }

    /** chatgpt_account_id claim from the access-token JWT (needed by the Codex backend). */
    fun accountId(accessToken: String): String? {
        return try {
            val parts = accessToken.split(".")
            if (parts.size < 2) return null
            val payload = String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            JSONObject(payload).optJSONObject("https://api.openai.com/auth")?.optString("chatgpt_account_id")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val ISSUER = "https://auth.openai.com"
        const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val TOKEN_URL = "$ISSUER/oauth/token"
        const val DEVICE_PAGE = "$ISSUER/codex/device"
        const val API_BASE = "https://chatgpt.com/backend-api/codex"
    }
}
