package com.abhinavxt.novelforge.data.infra.llm

import com.abhinavxt.novelforge.data.translation.AiCompletions
import com.abhinavxt.novelforge.data.translation.TranslationSettings

/**
 * Provider-agnostic LLM completion gateway (Infrastructure layer).
 * Decouples AI Core components (such as [AiSiteAnalyzer]) from specific
 * SDKs/endpoints (Claude, OpenAI, Gemini, DeepSeek, OpenRouter, Custom/VPS).
 */
interface LlmGateway {
    fun isConfigured(): Boolean
    suspend fun complete(systemPrompt: String, userPrompt: String): String?
}

class SettingsLlmGateway(
    private val settings: TranslationSettings
) : LlmGateway {

    override fun isConfigured(): Boolean = AiCompletions.isConfigured(settings.config.value)

    override suspend fun complete(systemPrompt: String, userPrompt: String): String? {
        val config = settings.config.value
        return AiCompletions.use(config) { complete ->
            complete(systemPrompt, userPrompt)
        }
    }
}
