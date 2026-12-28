package com.klara.guia

data class CloudProvider(
    val id: String,
    val label: String,
    val url: String,
    val model: String,
    val keyHint: String,
)

/** Predefined OpenAI-compatible providers; "custom" lets the user type any endpoint. */
val CLOUD_PROVIDERS = listOf(
    CloudProvider(
        "nous", "Nous",
        "https://inference-api.nousresearch.com/v1/chat/completions",
        "google/gemini-3.5-flash-lite",
        "Clave de Nous Portal (portal.nousresearch.com) o tu token de Hermes.",
    ),
    CloudProvider(
        "openrouter", "OpenRouter",
        "https://openrouter.ai/api/v1/chat/completions",
        "google/gemini-3.5-flash-lite",
        "Clave en openrouter.ai/keys.",
    ),
    CloudProvider(
        "gemini", "Gemini",
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        "gemini-3.5-flash-lite",
        "Clave de Google AI Studio (aistudio.google.com).",
    ),
    CloudProvider(
        "openai", "OpenAI",
        "https://api.openai.com/v1/chat/completions",
        "gpt-5.4-mini",
        "Clave en platform.openai.com.",
    ),
    CloudProvider(
        "custom", "Personalizado", "", "",
        "Cualquier endpoint compatible con OpenAI (/chat/completions) con visión.",
    ),
)

fun providerById(id: String): CloudProvider = CLOUD_PROVIDERS.firstOrNull { it.id == id } ?: CLOUD_PROVIDERS.first()
