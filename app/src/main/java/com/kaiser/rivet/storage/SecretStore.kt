package com.kaiser.rivet.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecretStore internal constructor(context: Context, private val keyProvider: () -> SecretKey) {
    constructor(context: Context) : this(context, { androidKey() })

    internal constructor(context: Context, testKey: SecretKey) : this(context, { testKey })

    internal val workerRecipients = WorkerRecipients(this, keyProvider)

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun saveApiKey(providerId: String, apiKey: String): Boolean = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(providerId, encodeSecretRecord(cipher.iv, ciphertext))
            .commit()
    } catch (e: GeneralSecurityException) {
        false
    } catch (e: IOException) {
        false
    } catch (e: RuntimeException) {
        // A keystore Rivet cannot reach must fail closed instead of taking the app down.
        false
    }

    // Plaintext leaves this boundary only while constructing a provider
    // request. It is never copied into UI state or persistent configuration.
    fun apiKey(providerId: String): String? {
        val stored = prefs.getString(providerId, null) ?: return null
        val record = decodeSecretRecord(stored) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                encryptionKey(),
                GCMParameterSpec(GCM_TAG_BITS, record.iv),
            )
            cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(record.ciphertext), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    fun hasApiKey(providerId: String): Boolean = apiKey(providerId) != null

    // Re-saving a key chooses a new credential generation. Bind that change without
    // persisting a second copy, the plaintext, or a guessable hash of the plaintext.
    internal fun encryptedApiKeyRevision(providerId: String): String? =
        prefs.getString(providerId, null)?.let { record ->
            java.security.MessageDigest.getInstance("SHA-256").digest(record.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

    internal fun encryptProviderHeader(providerId: String, index: Int, value: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        cipher.updateAAD(headerAad(providerId, index))
        HEADER_PREFIX + encodeSecretRecord(cipher.iv, cipher.doFinal(value.toByteArray(Charsets.UTF_8)))
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    internal fun decryptProviderHeader(providerId: String, index: Int, value: String): String? {
        if (!value.startsWith(HEADER_PREFIX)) return null
        val record = decodeSecretRecord(value.removePrefix(HEADER_PREFIX)) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(GCM_TAG_BITS, record.iv))
            cipher.updateAAD(headerAad(providerId, index))
            String(cipher.doFinal(record.ciphertext), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    internal fun isTaggedProviderHeader(value: String): Boolean = value.startsWith(HEADER_PREFIX)

    fun clearApiKey(providerId: String) {
        prefs.edit().remove(providerId).apply()
    }

    // GitHub's PAT lives in its own slot so it can never collide with a provider id and
    // is only ever read by the credential-file writer, never by provider requests.
    fun saveGitHubToken(token: String): Boolean = saveApiKey(GITHUB_SLOT, token)

    fun gitHubToken(): String? = apiKey(GITHUB_SLOT)

    fun clearGitHubToken() {
        clearApiKey(GITHUB_SLOT)
    }

    // OAuth credential bundles (e.g. ChatGPT plan sign-in) live in a separate
    // namespaced slot so the one-secret-per-providerId invariant of the apiKey
    // methods is never disturbed. Same AES-256-GCM + providerId-as-AAD scheme.
    fun saveOAuthBundle(providerId: String, json: String): Boolean = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(oauthPrefsKey(providerId), encodeSecretRecord(cipher.iv, ciphertext))
            .commit()
    } catch (e: GeneralSecurityException) {
        false
    } catch (e: IOException) {
        false
    } catch (e: RuntimeException) {
        // A keystore Rivet cannot reach must fail closed instead of taking the app down.
        false
    }

    fun oauthBundle(providerId: String): String? {
        val stored = prefs.getString(oauthPrefsKey(providerId), null) ?: return null
        val record = decodeSecretRecord(stored) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                encryptionKey(),
                GCMParameterSpec(GCM_TAG_BITS, record.iv),
            )
            cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(record.ciphertext), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    fun clearOAuthBundle(providerId: String) {
        prefs.edit().remove(oauthPrefsKey(providerId)).apply()
    }

    /**
     * Decryptable credential values, for redacting live tool output. This is the same
     * data the provider and GitHub paths use; callers must not print the result.
     */
    fun sensitiveValues(): Set<String> {
        val values = linkedSetOf<String>()
        for ((key, stored) in prefs.all) {
            val encoded = stored as? String ?: continue
            val record = decodeSecretRecord(encoded) ?: continue
            val isOAuth = key.endsWith(":oauth")
            val aad = if (isOAuth) key.removeSuffix(":oauth") else key
            val plain = decryptRecord(aad, record) ?: continue
            if (isOAuth) {
                addOAuthValues(plain, values)
            } else {
                plain.takeIf { it.length >= 8 }?.let(values::add)
            }
        }
        return values
    }

    private fun addOAuthValues(plain: String, values: MutableSet<String>) {
        val json = try { Json.parseToJsonElement(plain).jsonObject } catch (_: Exception) { return }
        for (field in listOf("access_token", "refresh_token", "id_token", "token")) {
            (json[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.length >= 8 }?.let(values::add)
        }
    }

    private fun decryptRecord(aad: String, record: SecretRecord): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(GCM_TAG_BITS, record.iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        String(cipher.doFinal(record.ciphertext), Charsets.UTF_8)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun oauthPrefsKey(providerId: String) = "$providerId:oauth"

    private fun encryptionKey(): SecretKey = keyProvider()

    private companion object {
        const val PREFS_NAME = "rivet_secret_ciphertext_v1"
        const val KEY_ALIAS = "rivet_api_key_aes_v1"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val HEADER_PREFIX = "rivet-encrypted:v1:"
        const val GITHUB_SLOT = "github.com"
        val keyLock = Any()

        private fun androidKey(): SecretKey = synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
                return@synchronized it
            }
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                KEYSTORE_PROVIDER,
            )
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generator.generateKey()
        }
    }

    private fun headerAad(providerId: String, index: Int) =
        "$providerId\u0000provider-header\u0000$index".toByteArray(Charsets.UTF_8)
}

internal data class SecretRecord(
    val iv: ByteArray,
    val ciphertext: ByteArray,
)

internal fun encodeSecretRecord(iv: ByteArray, ciphertext: ByteArray): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    return "v1:${encoder.encodeToString(iv)}:${encoder.encodeToString(ciphertext)}"
}

internal fun decodeSecretRecord(encoded: String): SecretRecord? {
    val parts = encoded.split(':', limit = 3)
    if (parts.size != 3 || parts[0] != "v1") return null
    return try {
        val decoder = Base64.getUrlDecoder()
        val iv = decoder.decode(parts[1])
        val ciphertext = decoder.decode(parts[2])
        if (iv.size != 12 || ciphertext.size < 16) null
        else SecretRecord(iv, ciphertext)
    } catch (e: IllegalArgumentException) {
        null
    }
}
