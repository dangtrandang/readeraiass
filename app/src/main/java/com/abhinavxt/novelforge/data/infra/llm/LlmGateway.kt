package com.abhinavxt.novelforge.data.infra.llm

import com.abhinavxt.novelforge.data.translation.AiCompletions
import com.abhinavxt.novelforge.data.translation.TranslationSettings
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.delay

/**
 * Provider-agnostic LLM completion gateway (Infrastructure layer).
 * Decouples AI Core components ([AiSiteAnalyzer], [NovelMemoryUpdater], etc.)
 * from specific SDKs/endpoints (Claude, OpenAI, Gemini, DeepSeek, OpenRouter, Custom/VPS).
 */
interface LlmGateway {
    fun isConfigured(): Boolean
    suspend fun complete(systemPrompt: String, userPrompt: String): String?
}

/**
 * [LlmGateway] backed by [TranslationSettings] + [AiCompletions], with automatic
 * exponential backoff on HTTP 429 / rate-limit errors.
 */
class SettingsLlmGateway(
    private val settings: TranslationSettings,
    private val maxRetries: Int = 2,
    private val initialBackoffMs: Long = 1_500L,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val invoker: suspend (system: String, user: String) -> String? = { sys, usr ->
        val config = settings.config.value
        AiCompletions.use(config) { complete -> complete(sys, usr) }
    }
) : LlmGateway {

    override fun isConfigured(): Boolean = AiCompletions.isConfigured(settings.config.value)

    override suspend fun complete(systemPrompt: String, userPrompt: String): String? {
        var attempt = 0
        var backoff = initialBackoffMs
        while (true) {
            try {
                return invoker(systemPrompt, userPrompt)
            } catch (e: Exception) {
                val isRateLimit = isRateLimitError(e)
                if (!isRateLimit || attempt >= maxRetries) throw e
                attempt++
                Logger.w("LlmGateway", "Rate limited (attempt $attempt/$maxRetries), retrying in ${backoff}ms")
                delayFn(backoff)
                backoff *= 2
            }
        }
    }

    companion object {
        internal fun isRateLimitError(e: Throwable): Boolean {
            val msg = e.message.orEmpty()
            return msg.contains("429") ||
                msg.contains("rate-limit", ignoreCase = true) ||
                msg.contains("rate limit", ignoreCase = true) ||
                msg.contains("RESOURCE_EXHAUSTED", ignoreCase = true)
        }
    }
}
