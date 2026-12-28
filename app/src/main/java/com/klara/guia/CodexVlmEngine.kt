package com.klara.guia

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * ChatGPT-subscription engine: calls the Codex backend (Responses API) with the OAuth access token.
 * Request/header shape mirrors what the official Codex CLI / Hermes send.
 */
class CodexVlmEngine(
    private val auth: CodexAuth,
    private val model: String,
) : VlmEngine {
    override val label: String = model

    override suspend fun describe(jpeg: ByteArray, question: String, previous: String?): String =
        withContext(Dispatchers.IO) {
            val token = auth.accessToken() ?: throw IOException("inicia sesión con tu cuenta ChatGPT en Ajustes")
            val accountId = auth.accountId(token)
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            val content = JSONArray()
                .put(JSONObject().put("type", "input_text").put("text", buildUserText(question, previous)))
                .put(
                    JSONObject().put("type", "input_image")
                        .put("image_url", "data:image/jpeg;base64,$b64")
                )
            val input = JSONArray().put(
                JSONObject().put("type", "message").put("role", "user").put("content", content)
            )
            val body = JSONObject()
                .put("model", model)
                .put("instructions", SYSTEM_PROMPT)
                .put("input", input)
                .put("store", false)
                .put("stream", true)
                .put("reasoning", JSONObject().put("effort", "low").put("summary", "auto"))
                .put("include", JSONArray())

            val conn = (URL(CodexAuth.API_BASE + "/responses").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("originator", "codex_cli_rs")
                setRequestProperty("User-Agent", "codex_cli_rs/0.0.0")
                if (!accountId.isNullOrBlank()) setRequestProperty("ChatGPT-Account-ID", accountId)
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    throw IOException("HTTP $code: ${err.take(180)}")
                }
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { parseSse(it) }
                if (raw.isBlank()) throw IOException("respuesta vacía")
                cleanText(raw)
            } finally {
                conn.disconnect()
            }
        }

    private fun parseSse(reader: BufferedReader): String {
        val deltas = StringBuilder()
        var completedText: String? = null
        var error: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.substringAfter("data:").trim()
            if (data == "[DONE]") break
            if (data.isBlank() || !data.startsWith("{")) continue
            val j = try {
                JSONObject(data)
            } catch (_: Exception) {
                continue
            }
            when (j.optString("type")) {
                "response.output_text.delta" -> deltas.append(j.optString("delta"))
                "response.completed" -> completedText = extractCompleted(j.optJSONObject("response"))
                "response.failed", "error" -> {
                    error = j.optJSONObject("response")?.optJSONObject("error")?.optString("message")
                        ?: j.optJSONObject("error")?.optString("message")
                        ?: j.optString("message").ifBlank { "error de ChatGPT" }
                }
            }
        }
        if (error != null) throw IOException(error)
        return if (deltas.isNotBlank()) deltas.toString() else (completedText ?: "")
    }

    private fun extractCompleted(response: JSONObject?): String? {
        val out = response?.optJSONArray("output") ?: return null
        val sb = StringBuilder()
        for (i in 0 until out.length()) {
            val item = out.optJSONObject(i) ?: continue
            val parts = item.optJSONArray("content") ?: continue
            for (j in 0 until parts.length()) {
                val part = parts.optJSONObject(j) ?: continue
                if (part.optString("type") == "output_text") sb.append(part.optString("text"))
            }
        }
        return sb.toString().ifBlank { null }
    }
}
