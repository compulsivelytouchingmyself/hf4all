package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts imported SSH private keys and optional SSH passwords using an AES-256-GCM key
 * protected by AndroidKeyStore. Plaintext secrets are never stored in Room, logs, or preferences.
 */
interface SecretVault {
    fun storeSecret(plainBytes: ByteArray, existingId: String? = null): String
    fun readSecretBytes(secretId: String): ByteArray?
    fun deleteSecret(secretId: String)
    fun hasSecret(secretId: String?): Boolean
}

class KeystoreSecretStore(context: Context) : SecretVault {

    private val vaultDir = File(context.filesDir, "hf4all_vault").apply { mkdirs() }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun storeSecret(plainBytes: ByteArray, existingId: String?): String {
        val id = sanitizeId(existingId ?: UUID.randomUUID().toString())
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainBytes)

        val target = resolveVaultFile(id)
        target.outputStream().use { out ->
            out.write(iv.size)
            out.write(iv)
            out.write(encrypted)
        }
        return id
    }

    override fun readSecretBytes(secretId: String): ByteArray? {
        val file = resolveVaultFile(sanitizeId(secretId))
        if (!file.exists()) return null
        val bytes = file.readBytes()
        if (bytes.size < 2) return null
        val ivLen = bytes[0].toInt() and 0xFF
        if (bytes.size <= 1 + ivLen) return null
        val iv = bytes.copyOfRange(1, 1 + ivLen)
        val ciphertext = bytes.copyOfRange(1 + ivLen, bytes.size)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    override fun deleteSecret(secretId: String) {
        val file = resolveVaultFile(sanitizeId(secretId))
        if (file.exists()) {
            file.delete()
        }
    }

    override fun hasSecret(secretId: String?): Boolean {
        if (secretId.isNullOrBlank()) return false
        return resolveVaultFile(sanitizeId(secretId)).exists()
    }

    private fun sanitizeId(raw: String): String {
        val clean = raw.replace(Regex("[^A-Za-z0-9_-]"), "")
        require(clean.isNotEmpty()) { "Invalid secret identifier." }
        return clean
    }

    private fun resolveVaultFile(safeId: String): File {
        val baseCanonical = vaultDir.canonicalFile
        val target = File(baseCanonical, "$safeId.enc").canonicalFile
        require(target.path.startsWith(baseCanonical.path + File.separator)) {
            "Secret path escaped vault directory."
        }
        return target
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "hf4all_secret_vault_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
