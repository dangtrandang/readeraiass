package com.abhinavxt.novelforge.data.translation

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.security.SecretVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TranslationSettingsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(TranslationSettings.PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private class FakeSecretVault(private val failWrites: Boolean = false) : SecretVault {
        val map = mutableMapOf<String, String>()
        override fun put(name: String, value: String?) {
            if (failWrites) throw IllegalStateException("Keystore unavailable")
            if (value == null) map.remove(name) else map[name] = value
        }
        override fun get(name: String): String? = map[name]
    }

    @Test
    fun `migrates legacy plaintext key to SecretVault and removes plaintext only after verify`() {
        val prefs = context.getSharedPreferences(TranslationSettings.PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("provider", AiProvider.OPENAI.name)
            .putString("api_key_OPENAI", "sk-legacy-123")
            .putString("model_OPENAI", "gpt-4o-mini")
            .commit()

        val vault = FakeSecretVault()
        val settings = TranslationSettings(context, vault)

        assertEquals(AiProvider.OPENAI, settings.config.value.provider)
        assertEquals("gpt-4o-mini", settings.config.value.model)
        assertEquals("sk-legacy-123", settings.config.value.apiKey)
        assertEquals("sk-legacy-123", vault.get("translation_api_key_OPENAI"))
        assertFalse(prefs.contains("api_key_OPENAI"))
    }

    @Test
    fun `keeps legacy plaintext key intact when SecretVault fails`() {
        val prefs = context.getSharedPreferences(TranslationSettings.PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("provider", AiProvider.CLAUDE.name)
            .putString("api_key_CLAUDE", "sk-ant-legacy")
            .commit()

        val brokenVault = FakeSecretVault(failWrites = true)
        val settings = TranslationSettings(context, brokenVault)

        assertEquals("sk-ant-legacy", settings.config.value.apiKey)
        assertTrue(prefs.contains("api_key_CLAUDE"))
        assertNull(brokenVault.get("translation_api_key_CLAUDE"))
    }

    @Test
    fun `setApiKey stores in SecretVault and clears plaintext`() {
        val prefs = context.getSharedPreferences(TranslationSettings.PREFS, Context.MODE_PRIVATE)
        val vault = FakeSecretVault()
        val settings = TranslationSettings(context, vault)

        settings.setProvider(AiProvider.DEEPSEEK)
        settings.setApiKey("  ds-secret-key  ")

        assertEquals("ds-secret-key", settings.config.value.apiKey)
        assertEquals("ds-secret-key", vault.get("translation_api_key_DEEPSEEK"))
        assertFalse(prefs.contains("api_key_DEEPSEEK"))
    }
}
