package com.abhinavxt.novelforge.data.security

import android.content.Context
import com.abhinavxt.novelforge.data.sync.KeystoreSecretStore
import com.abhinavxt.novelforge.data.sync.SecretStore

/**
 * App-wide encrypted secret storage contract (M0b).
 * Backed by [KeystoreSecretStore] (AES-256-GCM via AndroidKeyStore) so WebDAV,
 * LLM API keys, and future TTS/VPS tokens share one encrypted vault.
 */
typealias SecretVault = SecretStore

object SecretVaultFactory {
    fun create(context: Context): SecretVault = KeystoreSecretStore(context.applicationContext)
}
