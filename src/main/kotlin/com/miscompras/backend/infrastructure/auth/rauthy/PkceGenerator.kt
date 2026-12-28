package com.miscompras.backend.infrastructure.auth.rauthy

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Cryptographic PKCE (`S256`) and opaque token generator backed by [SecureRandom].
 */
class PkceGenerator(
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    fun generateOpaqueValue(byteLength: Int = DEFAULT_TOKEN_BYTES): String {
        val bytes = ByteArray(byteLength)
        secureRandom.nextBytes(bytes)
        return encoder.encodeToString(bytes)
    }

    fun generateCodeChallengeS256(codeVerifier: String): String {
        require(codeVerifier.isNotBlank()) { "codeVerifier must not be blank." }
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return encoder.encodeToString(digest)
    }

    companion object {
        const val DEFAULT_TOKEN_BYTES: Int = 32
        const val CODE_VERIFIER_BYTES: Int = 48
        private val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    }
}
