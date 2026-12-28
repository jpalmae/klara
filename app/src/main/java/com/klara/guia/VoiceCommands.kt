package com.klara.guia

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.text.Normalizer

/**
 * Hands-free keyword control built on Android's SpeechRecognizer.
 * «Klara, mira» = one-shot description · «Klara, continuo» = continuous mode ·
 * «Klara, para» / «detente» / «deja de mirar» = stop · «Klara, ayuda» = read the commands.
 * Must be used from the main thread.
 */
class VoiceCommands(
    context: Context,
    private val onDescribe: () -> Unit,
    private val onContinuous: () -> Unit,
    private val onDeactivate: () -> Unit,
    private val onHelp: () -> Unit,
) : RecognitionListener {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var paused = false
    private var lastActionAt = 0L

    private val continuousPhrases = listOf(
        "klara continuo", "clara continuo", "klara modo continuo", "clara modo continuo", "modo continuo",
        "klara activa", "clara activa", "klara empieza", "clara empieza", "empieza a mirar",
        "klara mira siempre", "clara mira siempre", "klara mirando", "clara mirando",
        "mentra continuo", "mentra modo continuo",
    )
    private val describePhrases = listOf(
        "klara mira", "clara mira", "klara describe", "clara describe",
        "klara que hay delante", "clara que hay delante",
        "que hay delante", "que tienes delante",
        "describeme", "describeme lo que ves", "describelo",
        "mentra mira", "menta mira",
    )
    private val deactivatePhrases = listOf(
        "klara para", "clara para", "klara parar", "clara parar",
        "klara detente", "clara detente", "klara pausa", "clara pausa",
        "klara basta", "clara basta",
        "mentra para", "menta para", "mentra parar", "menta parar",
        "mentra detente", "mentra pausa", "mentra basta",
        "detente", "deja de mirar", "para de mirar", "no mires mas",
    )
    private val helpPhrases = listOf(
        "klara ayuda", "clara ayuda", "klara que puedo decir", "clara que puedo decir",
        "klara comandos", "clara comandos", "klara ayuda comandos",
    )

    fun start() {
        runOnMain {
            if (running) return@runOnMain
            running = true
            paused = false
            createRecognizer()
            listen()
        }
    }

    fun stop() {
        runOnMain {
            running = false
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
            try {
                recognizer?.destroy()
            } catch (_: Exception) {
            }
            recognizer = null
        }
    }

    /** Pause while the TTS speaks so the app doesn't hear (and react to) its own narration. */
    fun setPaused(value: Boolean) {
        runOnMain {
            if (paused == value) return@runOnMain
            paused = value
            if (!running) return@runOnMain
            if (paused) {
                try {
                    recognizer?.cancel()
                } catch (_: Exception) {
                }
            } else {
                listen()
            }
        }
    }

    private fun createRecognizer() {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(app).also { it.setRecognitionListener(this) }
    }

    private fun listen() {
        if (!running || paused) return
        val r = recognizer ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            r.startListening(intent)
        } catch (_: Exception) {
            scheduleRestart(800)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        handler.postDelayed({
            if (running && !paused) {
                try {
                    recognizer?.cancel()
                } catch (_: Exception) {
                }
                listen()
            }
        }, delayMs)
    }

    private fun handle(results: List<String>?) {
        if (results.isNullOrEmpty()) return
        val now = System.currentTimeMillis()
        for (raw in results) {
            val t = normalize(raw)
            if (t.isBlank()) continue
            if (helpPhrases.any { hasPhrase(t, it) }) {
                if (now - lastActionAt > 1200) {
                    lastActionAt = now
                    onHelp()
                }
                return
            }
            // «continuo» before «mira»: "klara mira siempre" must not read as a one-shot.
            if (continuousPhrases.any { hasPhrase(t, it) }) {
                if (now - lastActionAt > 1200) {
                    lastActionAt = now
                    onContinuous()
                }
                return
            }
            if (deactivatePhrases.any { hasPhrase(t, it) }) {
                if (now - lastActionAt > 1200) {
                    lastActionAt = now
                    onDeactivate()
                }
                return
            }
            if (describePhrases.any { hasPhrase(t, it) }) {
                if (now - lastActionAt > 1200) {
                    lastActionAt = now
                    onDescribe()
                }
                return
            }
        }
    }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    private fun hasPhrase(text: String, phrase: String): Boolean =
        Regex("(^| )" + Regex.escape(phrase) + "($| )").containsMatchIn(text)

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    // ---- RecognitionListener (main thread callbacks) ----

    override fun onResults(results: Bundle?) {
        handle(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        if (running && !paused) scheduleRestart(350)
    }

    override fun onPartialResults(partialResults: Bundle?) {
        handle(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
    }

    override fun onError(error: Int) {
        if (!running || paused) return
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                running = false
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> scheduleRestart(1000)
            SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                createRecognizer()
                scheduleRestart(600)
            }
            else -> scheduleRestart(400)
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
