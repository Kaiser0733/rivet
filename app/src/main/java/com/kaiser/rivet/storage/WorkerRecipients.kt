package com.kaiser.rivet.storage

import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.ProviderType
import com.kaiser.rivet.provider.decodeChatGptBundleRecord
import com.kaiser.rivet.subagent.RecipientSeal
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// A new provider gets a new UUID. An identical name, URL or model isn't proof of the account.
internal class WorkerRecipients(
    private val secrets: SecretStore,
    private val deviceKey: () -> SecretKey,
) {
    fun seal(config: ProviderConfig): RecipientSeal? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deviceKey())
        if (!authenticate(cipher, config)) return null
        // Empty plaintext: only a random IV and authentication tag go to disk.
        RecipientSeal(encodeSecretRecord(cipher.iv, cipher.doFinal()))
    }.getOrNull()

    fun matches(config: ProviderConfig, seal: RecipientSeal): Boolean = runCatching {
        val record = decodeSecretRecord(seal.encoded) ?: return false
        if (record.ciphertext.size != 16) return false
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deviceKey(), GCMParameterSpec(128, record.iv))
        authenticate(cipher, config) && cipher.doFinal(record.ciphertext).isEmpty()
    }.getOrDefault(false)

    private fun authenticate(cipher: Cipher, config: ProviderConfig): Boolean {
        fun field(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            cipher.updateAAD(ByteBuffer.allocate(4).putInt(bytes.size).array())
            if (bytes.isNotEmpty()) cipher.updateAAD(bytes)
        }
        field("rivet-worker-recipient/v1")
        field(config.type.name)
        field(config.baseUrl)
        field(config.headers.size.toString())
        for (header in config.headers) {
            field(header.name)
            field(header.value)
        }
        when (config.type) {
            ProviderType.Local -> return false
            ProviderType.ChatGptPlan -> {
                val plan = decodeChatGptBundleRecord(secrets.oauthBundle(config.id)) ?: return false
                if (plan.sub.isBlank() || plan.clientId.isBlank()) return false
                field(plan.sub)
                field(plan.clientId)
                plan.scopes.sorted().forEach(::field)
            }
            else -> field(secrets.apiKey(config.id)?.takeIf { it.isNotBlank() } ?: return false)
        }
        return true
    }
}
