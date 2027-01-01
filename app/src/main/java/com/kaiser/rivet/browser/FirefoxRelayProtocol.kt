package com.kaiser.rivet.browser

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Shared pairing helpers with firefox-extension/protocol.js (protocol 1). */
internal object FirefoxRelayProtocol {
    const val VERSION = 1
    const val CONTEXT = "rivet-firefox-pairing-v1"
    const val HEALTH_APP = "rivet-firefox-relay"
    const val WS_PATH = "/ws"
    const val HEALTH_PATH = "/health"
    private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val random = SecureRandom()

    fun normalizePairingCode(input: String?): String {
        if (input == null) return ""
        val code = input.uppercase().replace(Regex("[\\s-]"), "")
            .replace('I', '1').replace('L', '1').replace('O', '0')
        if (code.length != 8) return ""
        return if (code.all { it in CROCKFORD }) code else ""
    }

    fun formatPairingCode(input: String?): String {
        val code = normalizePairingCode(input)
        return if (code.isEmpty()) "" else "${code.take(4)}-${code.drop(4)}"
    }

    fun newPairingCode(): String = buildString {
        repeat(8) { append(CROCKFORD[random.nextInt(CROCKFORD.length)]) }
    }

    fun randomToken(bytes: Int = 32): String = base64url(ByteArray(bytes).also(random::nextBytes))

    fun randomNonce(): String = randomToken(32)

    fun base64url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun fromBase64url(text: String): ByteArray? = runCatching {
        Base64.getUrlDecoder().decode(text)
    }.getOrNull()

    fun sha256Bytes(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    fun keyFromToken(token: String): ByteArray = sha256Bytes(token)

    fun encodeKey(key: ByteArray): String = base64url(key)

    fun decodeKey(encoded: String): ByteArray? = fromBase64url(encoded)?.takeIf { it.size == 32 }

    fun hmac(key: ByteArray, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
    }

    fun authProof(key: ByteArray, clientNonce: String, serverNonce: String): String =
        base64url(hmac(key, "$CONTEXT|auth|$clientNonce|$serverNonce|$WS_PATH"))

    fun pairedProof(key: ByteArray, clientNonce: String, serverNonce: String): String =
        base64url(hmac(key, "$CONTEXT|paired|$clientNonce|$serverNonce"))

    fun readyProof(key: ByteArray, clientNonce: String, serverNonce: String): String =
        base64url(hmac(key, "$CONTEXT|ready|$clientNonce|$serverNonce"))

    fun sameSecret(expected: String, actual: String?): Boolean {
        if (actual == null || expected.length != actual.length) return false
        var diff = 0
        for (index in expected.indices) {
            diff = diff or (expected[index].code xor actual[index].code)
        }
        return diff == 0
    }
}
