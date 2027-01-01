package com.kaiser.rivet.browser

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
internal data class FirefoxPairing(
    val tokenId: String,
    val key: String,
    val profile: String,
    val createdAt: Long,
)

internal interface FirefoxRelayStore {
    fun load(): List<FirefoxPairing>
    fun save(pairings: List<FirefoxPairing>)
}

/** Private app storage keeps only the derived HMAC key, never the pairing token itself. */
internal class FirefoxRelayPreferences(context: Context) : FirefoxRelayStore {
    private val prefs = context.applicationContext.getSharedPreferences("firefox_relay", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): List<FirefoxPairing> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(FirefoxPairing.serializer()), raw)
        }.getOrDefault(emptyList()).filter {
            it.tokenId.isNotBlank() && FirefoxRelayProtocol.decodeKey(it.key) != null
        }
    }

    override fun save(pairings: List<FirefoxPairing>) {
        prefs.edit().putString(KEY, json.encodeToString(ListSerializer(FirefoxPairing.serializer()), pairings))
            .commit()
    }

    private companion object {
        const val KEY = "pairings-v1"
    }
}
