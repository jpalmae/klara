package com.klara.guia

import android.content.Context
import java.io.File

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("klara", Context.MODE_PRIVATE)

    var engine: String
        get() = sp.getString("engine", "cloud") ?: "cloud"
        set(v) = sp.edit().putString("engine", v).apply()

    var cloudUrl: String
        get() = sp.getString("cloud_url", DEFAULT_CLOUD_URL) ?: DEFAULT_CLOUD_URL
        set(v) = sp.edit().putString("cloud_url", v).apply()

    var cloudModel: String
        get() = sp.getString("cloud_model", DEFAULT_CLOUD_MODEL) ?: DEFAULT_CLOUD_MODEL
        set(v) = sp.edit().putString("cloud_model", v).apply()

    var cloudKey: String
        get() = sp.getString("cloud_key", "") ?: ""
        set(v) = sp.edit().putString("cloud_key", v).apply()

    /** Selected cloud provider preset: nous | openrouter | gemini | openai | custom. */
    var cloudProvider: String
        get() = sp.getString("cloud_provider", "nous") ?: "nous"
        set(v) = sp.edit().putString("cloud_provider", v).apply()

    /** API key stored per provider so switching providers doesn't lose them. */
    fun providerKey(id: String): String {
        val per = sp.getString("cloud_key_$id", null)
        if (per != null) return per
        return if (id == "nous") sp.getString("cloud_key", "") ?: "" else ""
    }

    fun setProviderKey(id: String, value: String) {
        sp.edit().putString("cloud_key_$id", value).apply()
    }

    var localModelPath: String
        get() = sp.getString("local_path", "") ?: ""
        set(v) = sp.edit().putString("local_path", v).apply()

    var localUseGpu: Boolean
        get() = sp.getBoolean("local_gpu", true)
        set(v) = sp.edit().putBoolean("local_gpu", v).apply()

    var intervalSec: Int
        get() = sp.getInt("interval", 4)
        set(v) = sp.edit().putInt("interval", v).apply()

    var speechRate: Float
        get() = sp.getFloat("rate", 1.0f)
        set(v) = sp.edit().putFloat("rate", v).apply()

    /** TTS voice name; empty = automatic (Latin American Spanish preferred). */
    var ttsVoice: String
        get() = sp.getString("tts_voice", "") ?: ""
        set(v) = sp.edit().putString("tts_voice", v).apply()

    /** Subscription login modes: "key" (API key) or "oauth" (own account). */
    var nousAuthMode: String
        get() = sp.getString("nous_auth_mode", "key") ?: "key"
        set(v) = sp.edit().putString("nous_auth_mode", v).apply()

    var openaiAuthMode: String
        get() = sp.getString("openai_auth_mode", "key") ?: "key"
        set(v) = sp.edit().putString("openai_auth_mode", v).apply()

    var nousAccess: String
        get() = sp.getString("nous_access", "") ?: ""
        set(v) = sp.edit().putString("nous_access", v).apply()

    var nousRefresh: String
        get() = sp.getString("nous_refresh", "") ?: ""
        set(v) = sp.edit().putString("nous_refresh", v).apply()

    var nousExpiresAt: Long
        get() = sp.getLong("nous_expires_at", 0L)
        set(v) = sp.edit().putLong("nous_expires_at", v).apply()

    var codexAccess: String
        get() = sp.getString("codex_access", "") ?: ""
        set(v) = sp.edit().putString("codex_access", v).apply()

    var codexRefresh: String
        get() = sp.getString("codex_refresh", "") ?: ""
        set(v) = sp.edit().putString("codex_refresh", v).apply()

    var codexExpiresAt: Long
        get() = sp.getLong("codex_expires_at", 0L)
        set(v) = sp.edit().putLong("codex_expires_at", v).apply()

    /** Hands-free voice commands ("Klara, mira" / "Klara, continuo" / "Klara, para"). */
    var voiceCommands: Boolean
        get() = sp.getBoolean("voice_commands", false)
        set(v) = sp.edit().putBoolean("voice_commands", v).apply()

    /** Last continuous-mode choice; restored when the app opens again. */
    var continuous: Boolean
        get() = sp.getBoolean("continuous", false)
        set(v) = sp.edit().putBoolean("continuous", v).apply()

    /** Last paired glasses (record persisted so connectDefault() works after a restart). */
    var lastDeviceModel: String
        get() = sp.getString("last_device_model", "") ?: ""
        set(v) = sp.edit().putString("last_device_model", v).apply()

    var lastDeviceName: String
        get() = sp.getString("last_device_name", "") ?: ""
        set(v) = sp.edit().putString("last_device_name", v).apply()

    var lastDeviceAddress: String
        get() = sp.getString("last_device_address", "") ?: ""
        set(v) = sp.edit().putString("last_device_address", v).apply()

    fun defaultModelPath(context: Context): String = File(context.filesDir, "models/$MODEL_FILENAME").path

    companion object {
        const val DEFAULT_CLOUD_URL = "https://inference-api.nousresearch.com/v1/chat/completions"
        const val DEFAULT_CLOUD_MODEL = "google/gemini-3.5-flash-lite"
        const val MODEL_FILENAME = "gemma-4-E2B-it.litertlm"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
    }
}
