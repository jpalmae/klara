package com.klara.guia

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

data class VoiceOption(val name: String, val label: String)

/** Spanish TTS. Primary output channel of the app for a blind user. */
class TtsNarrator(context: Context) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(context.applicationContext, this)

    @Volatile
    private var ready = false

    @Volatile
    private var pending: String? = null

    @Volatile
    var onReady: (() -> Unit)? = null

    @Volatile
    var onSpeaking: ((Boolean) -> Unit)? = null

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                onSpeaking?.invoke(true)
            }

            override fun onDone(utteranceId: String?) {
                onSpeaking?.invoke(false)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onSpeaking?.invoke(false)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                onSpeaking?.invoke(false)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                onSpeaking?.invoke(false)
            }
        })
    }

    @Volatile
    var rate: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.5f, 2.0f)
            if (ready) tts.setSpeechRate(field)
        }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        applyDefaultLanguage()
        tts.setSpeechRate(rate)
        ready = true
        pending?.let {
            pending = null
            tts.speak(it, TextToSpeech.QUEUE_FLUSH, null, "guide")
        }
        onReady?.invoke()
    }

    /** Default: Latin American Spanish if the engine has it, otherwise Spain Spanish. */
    private fun applyDefaultLanguage() {
        for (tag in listOf(Locale("es", "MX"), Locale("es", "US"), Locale("es", "419"), Locale("es", "ES"))) {
            val result = tts.setLanguage(tag)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) return
        }
        tts.setLanguage(Locale.getDefault())
    }

    /** Spanish voices offered by the installed TTS engine, Latin American variants first. */
    fun spanishVoices(): List<VoiceOption> {
        if (!ready) return emptyList()
        val voices = try {
            tts.voices.orEmpty().filter { it.locale.language == "es" }
        } catch (_: Exception) {
            emptyList()
        }
        val sorted = voices.sortedWith(
            compareByDescending<Voice> { it.quality }
                .thenBy { it.isNetworkConnectionRequired }
                .thenBy { it.name }
        )
        val seen = LinkedHashSet<String>()
        val options = ArrayList<VoiceOption>()
        for (v in sorted) {
            val label = voiceLabel(v)
            if (seen.add(label)) options.add(VoiceOption(v.name, label))
        }
        return options.sortedBy { labelRank(it.label) }
    }

    private fun voiceLabel(v: Voice): String {
        val region = v.locale.country.uppercase(Locale.ROOT)
        val base = when (region) {
            "ES" -> "Español (España)"
            "MX" -> "Español (México)"
            "US", "419" -> "Español (latinoamericano)"
            "" -> "Español (${v.locale.displayLanguage})"
            else -> "Español (" + Locale("", region).getDisplayCountry(Locale("es", "ES")) + ")"
        }
        return if (v.isNetworkConnectionRequired) "$base · en línea" else base
    }

    private fun labelRank(label: String): Int = when {
        label.contains("México") -> 0
        label.contains("latinoamericano") -> 1
        label.contains("España") -> 3
        else -> 2
    }

    /** Pass null/blank to go back to the automatic (Latin American) default. */
    fun setVoice(name: String?) {
        if (!ready) return
        if (name.isNullOrBlank()) {
            applyDefaultLanguage()
            return
        }
        val voice = try {
            tts.voices.orEmpty().firstOrNull { it.name == name }
        } catch (_: Exception) {
            null
        } ?: return
        try {
            tts.setLanguage(voice.locale)
            tts.setVoice(voice)
        } catch (_: Exception) {
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        if (text.isBlank()) return
        if (!ready) {
            pending = text
            return
        }
        tts.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "guide-${System.nanoTime()}")
    }

    fun stop() {
        if (ready) tts.stop()
    }

    fun shutdown() {
        try {
            tts.stop()
            tts.shutdown()
        } catch (_: Exception) {
        }
    }
}
