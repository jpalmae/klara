package com.klara.guia

import android.util.Base64
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

const val SYSTEM_PROMPT =
    "Eres los ojos de una persona ciega. Describe en una o dos frases claras y concretas, en español, lo que se ve " +
        "ahora mismo en la cámara que lleva puesta. Empieza por lo más importante para moverse o entender la escena: " +
        "obstáculos, personas, puertas, escaleras, letreros, objetos. Si hay texto legible, léelo; si hay un precio o " +
        "dinero, recítalo. No inventes lo que no se ve; si la imagen está borrosa u oscura, dilo. Responde solo con la " +
        "descripción, sin comillas ni viñetas."

const val DEFAULT_QUESTION = "¿Qué hay delante?"

interface VlmEngine {
    val label: String
    suspend fun describe(jpeg: ByteArray, question: String, previous: String?): String
}

fun buildUserText(question: String, previous: String?): String {
    val q = question.ifBlank { DEFAULT_QUESTION }
    return if (previous.isNullOrBlank()) q
    else "$q\n(Contexto: antes se veía «$previous». Céntrate en lo que se ve ahora.)"
}

fun cleanText(raw: String): String =
    raw.trim().trim('"', '\u201C', '\u201D', '\'', '\u2018', '\u2019').replace(Regex("\\s+"), " ").trim()

/** Word-level Jaccard; used to avoid repeating the same sentence in continuous mode. */
fun similarity(a: String, b: String): Double {
    val x = a.lowercase().trim()
    val y = b.lowercase().trim()
    if (x == y) return 1.0
    if (x.isEmpty() || y.isEmpty()) return 0.0
    val wa = x.split(Regex("[\\s,.;:]+")).filter { it.isNotBlank() }.toSet()
    val wb = y.split(Regex("[\\s,.;:]+")).filter { it.isNotBlank() }.toSet()
    val inter = wa.intersect(wb).size.toDouble()
    val union = wa.union(wb).size.toDouble()
    return if (union == 0.0) 0.0 else inter / union
}

/** Any OpenAI-compatible /chat/completions endpoint with a vision model. */
class CloudVlmEngine(
    private val endpoint: String,
    private val model: String,
    private val apiKey: String,
) : VlmEngine {
    override val label: String = model

    override suspend fun describe(jpeg: ByteArray, question: String, previous: String?): String =
        withContext(Dispatchers.IO) {
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            val userContent = JSONArray()
                .put(JSONObject().put("type", "text").put("text", buildUserText(question, previous)))
                .put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                )
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                .put(JSONObject().put("role", "user").put("content", userContent))
            val body = JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("max_tokens", 170)
                .put("temperature", 0.3)
            // Nous Portal requires reasoning on some models; "minimal" keeps latency down.
            if (endpoint.contains("nousresearch")) body.put("reasoning_effort", "minimal")

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (code !in 200..299) throw IOException("HTTP $code: ${text.take(160)}")
                val message = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                val raw = message.opt("content")
                val out = when (raw) {
                    is String -> raw
                    is JSONArray -> (0 until raw.length()).joinToString(" ") { i ->
                        raw.optJSONObject(i)?.optString("text") ?: ""
                    }
                    else -> ""
                }
                cleanText(out)
            } finally {
                conn.disconnect()
            }
        }
}

/** Gemma 4 E2B (and any other .litertlm multimodal model) running on the phone with LiteRT-LM. */
class LocalVlmEngine(
    private val modelPath: String,
    private val useGpu: Boolean,
    private val cacheDir: String,
) : VlmEngine {
    override val label: String = "Gemma 4 E2B local"
    private val mutex = Mutex()

    @Volatile
    private var engine: Engine? = null

    private suspend fun ensureEngine(): Engine = mutex.withLock {
        engine ?: withContext(Dispatchers.IO) {
            val file = File(modelPath)
            if (!file.isFile) throw IOException("Falta el modelo local (${file.name}). Descárgalo en Ajustes.")
            val backend = if (useGpu) Backend.GPU() else Backend.CPU()
            val config = EngineConfig(
                modelPath = modelPath,
                backend = backend,
                visionBackend = backend,
                cacheDir = cacheDir,
            )
            Engine(config).also {
                it.initialize()
                engine = it
            }
        }
    }

    /** Loads the model now, so the first "describe" doesn't pay the startup cost. */
    suspend fun warmUp() {
        ensureEngine()
    }

    override suspend fun describe(jpeg: ByteArray, question: String, previous: String?): String =
        withContext(Dispatchers.Default) {
            val eng = ensureEngine()
            eng.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(SYSTEM_PROMPT),
                    samplerConfig = SamplerConfig(topK = 10, topP = 0.95, temperature = 0.3),
                )
            ).use { conversation ->
                val msg = conversation.sendMessage(
                    Contents.of(
                        Content.ImageBytes(jpeg),
                        Content.Text(buildUserText(question, previous)),
                    )
                )
                cleanText(msg.toString())
            }
        }

    fun closeEngine() {
        try {
            engine?.close()
        } catch (_: Exception) {
        }
        engine = null
    }
}
