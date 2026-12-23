package com.sphinx.peel.engine

/// Detects raw Sphinx runner bridge error replies caused by an invalid or rejected model API key
/// (e.g. `"Sorry, that didn't work: agent failed after 0 step(s) on ... (HTTP 401: ...)"`) and turns
/// them into a clean, user-friendly message without exposing raw provider JSON or API key fragments.
/// Pure and JVM-tested.
object AgentErrorDisplay {
    data class ApiKeyRejected(val provider: String?)

    private val bridgePrefix = Regex(
        """^(?:sorry,\s+that\s+didn't\s+work:\s*|agent\s+failed\s+after\s+\d+\s+step\(s\))""",
        RegexOption.IGNORE_CASE,
    )

    private val authFailure = Regex(
        """\bHTTP\s*40[13]\b|authentication_error|invalid_api_key|invalid\s+x-api-key|api_key_invalid|incorrect\s+api\s+key""",
        RegexOption.IGNORE_CASE,
    )

    private val modelProvider = Regex(
        """\bon\s+([a-z0-9_-]+)/""",
        RegexOption.IGNORE_CASE,
    )

    /// Returns [ApiKeyRejected] when [text] is a runner bridge error reply caused by a rejected API key,
    /// or `null` for ordinary messages and non-auth failures.
    fun detectApiKeyError(text: String): ApiKeyRejected? {
        val trimmed = text.trim()
        if (!bridgePrefix.containsMatchIn(trimmed)) return null
        if (!authFailure.containsMatchIn(trimmed)) return null
        return ApiKeyRejected(provider = detectProvider(trimmed))
    }

    /// Replaces a raw bridge API-key error reply with a clean user-facing message (hiding raw JSON and
    /// any key fragments), leaving all other text unchanged.
    fun sanitize(text: String): String {
        val error = detectApiKeyError(text) ?: return text
        return if (error.provider != null) {
            "Your ${error.provider} API key was rejected. Check your key in Peel settings."
        } else {
            "Your API key was rejected. Check your key in Peel settings."
        }
    }

    private fun detectProvider(text: String): String? {
        val fromModel = modelProvider.find(text)?.groupValues?.getOrNull(1)?.lowercase()
        fromModel?.let { canonicalProvider(it) }?.let { return it }

        val lower = text.lowercase()
        return when {
            "openrouter" in lower -> "OpenRouter"
            "anthropic" in lower || "x-api-key" in lower -> "Anthropic"
            "openai" in lower -> "OpenAI"
            "google" in lower || "gemini" in lower || "api_key_invalid" in lower -> "Google"
            else -> null
        }
    }

    private fun canonicalProvider(raw: String): String? = when (raw) {
        "openrouter" -> "OpenRouter"
        "anthropic" -> "Anthropic"
        "openai" -> "OpenAI"
        "google", "gemini" -> "Google"
        else -> null
    }
}
