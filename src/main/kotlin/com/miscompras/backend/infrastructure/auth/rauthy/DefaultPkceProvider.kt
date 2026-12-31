package com.miscompras.backend.infrastructure.auth.rauthy

import com.miscompras.backend.contracts.auth.PkceProvider
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Cryptographic PKCE (`S256`) and opaque token generator backed by [SecureRandom].
 */
class DefaultPkceProvider(
    private val secureRandom: SecureRandom = SecureRandom(),
) : PkceProvider {
    override fun generateOpaqueValue(byteLength: Int): String {
        val bytes = ByteArray(byteLength)
        secureRandom.nextBytes(bytes)
        return encoder.encodeToString(bytes)
    }

    override fun generateCodeChallengeS256(codeVerifier: String): String {
        require(codeVerifier.isNotBlank()) { "codeVerifier must not be blank." }
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return encoder.encodeToString(digest)
    }

    private companion object {
        val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    }
}
