package com.abhinavxt.novelforge.data.translation

import com.abhinavxt.novelforge.data.UserFacingException
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * The one place the user's AI engine (Settings → Translation) becomes a completion client, so
 * translation and the reader's helpers always reach the same provider with the same key.
 */
object AiCompletions {

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    /** An engine, model and key (or address, for the reader's own server) are all set. */
    fun isConfigured(config: TranslationConfig): Boolean = problem(config) == null

    /** Throws the message the reader should see if [config] can't make AI calls yet. */
    fun check(config: TranslationConfig) {
        problem(config)?.let { throw UserFacingException(it) }
    }

    private fun problem(config: TranslationConfig): String? = when {
        config.engine != TranslationEngine.AI -> "Choose an AI engine in Settings → Translation."
        config.model.isBlank() -> "Choose a model in Settings → Translation."
        config.provider == AiProvider.CLAUDE ->
            "Add your Claude API key in Settings → Translation.".takeIf { config.apiKey.isBlank() }
        config.baseUrl.isBlank() -> "Add the translator's address in Settings → Translation."
        config.apiKey.isBlank() && config.provider != AiProvider.CUSTOM ->
            "Add your ${config.provider.label} API key in Settings → Translation."
        else -> null
    }

    /** Runs [block] with a completion call for [config]'s provider; a Claude client is closed after. */
    suspend fun <T> use(config: TranslationConfig, block: suspend (suspend (String, String) -> String?) -> T): T {
        check(config)
        val cleanModel = normalizeModelId(config.provider, config.model)
        return when (config.provider) {
            AiProvider.CLAUDE -> ClaudeCompletion(config.apiKey, cleanModel).use { claude -> block(claude::complete) }
            else -> block(OpenAiCompatibleCompletion(config.baseUrl, config.apiKey, cleanModel)::complete)
        }
    }

    private fun normalizeModelId(provider: AiProvider, raw: String): String {
        val trimmed = raw.trim()
        return if (provider == AiProvider.GEMINI) {
            trimmed.removePrefix("models/").removePrefix("gemini/")
        } else {
            trimmed
        }
    }

    /**
     * Fetches the live model list from the configured provider's `/models` endpoint.
     */
    suspend fun fetchModels(config: TranslationConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val reqBuilder = when (config.provider) {
                AiProvider.CLAUDE -> {
                    require(config.apiKey.isNotBlank()) { "Enter your Claude API key first." }
                    Request.Builder()
                        .url("https://api.anthropic.com/v1/models")
                        .header("x-api-key", config.apiKey.trim())
                        .header("anthropic-version", "2023-06-01")
                }
                else -> {
                    val base = config.baseUrl
                    require(base.isNotBlank()) { "Enter the API address first." }
                    if (config.provider != AiProvider.CUSTOM) {
                        require(config.apiKey.isNotBlank()) { "Enter your ${config.provider.label} API key first." }
                    }
                    Request.Builder()
                        .url("$base/models")
                        .apply {
                            if (config.apiKey.isNotBlank()) {
                                header("Authorization", "Bearer ${config.apiKey.trim()}")
                            }
                        }
                }
            }
            val request = reqBuilder.get().build()
            probeClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    error("HTTP ${response.code}: ${body.take(240)}")
                }
                val root = JsonParser.parseString(body).asJsonObject
                val data = root.getAsJsonArray("data")
                    ?: root.getAsJsonArray("models")
                    ?: error("No models array in API response")
                val ids = mutableListOf<String>()
                for (el in data) {
                    val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val rawId = obj.get("id")?.asString
                        ?: obj.get("name")?.asString
                        ?: continue
                    val clean = if (config.provider == AiProvider.GEMINI) {
                        rawId.removePrefix("models/")
                    } else {
                        rawId
                    }.trim()
                    if (clean.isNotEmpty()) ids.add(clean)
                }
                ids.distinct().sorted()
            }
        }
    }

    /**
     * Sends a minimal completion ping to verify key, endpoint, and selected model work.
     * Returns elapsed latency in milliseconds on success.
     */
    suspend fun testConnection(config: TranslationConfig): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val start = System.currentTimeMillis()
            val reply = use(config) { complete ->
                complete("You are a connectivity probe. Reply with OK.", "ping")
            }
            require(!reply.isNullOrBlank()) { "Provider returned an empty response." }
            System.currentTimeMillis() - start
        }
    }
}
