package com.miscompras.backend.flags.security

import com.miscompras.core.contracts.flags.FlagAccessError
import com.miscompras.core.contracts.flags.FlagAccessException
import java.security.MessageDigest

/**
 * Server-only port verifying caller credentials for `platform=BACKEND` bootstrap snapshot access.
 *
 * Supports zero-downtime secret rotation by validating against a set of active tokens.
 */
interface BackendBootstrapSecretVerifier {
    /**
     * Verifies [providedSecret] against active backend bootstrap secrets in constant time.
     *
     * @throws FlagAccessException with [FlagAccessError.Unauthorized] if missing, unconfigured, or invalid.
     */
    fun verifyOrThrow(providedSecret: String?)
}

/**
 * Default constant-time [BackendBootstrapSecretVerifier] evaluating every configured active secret
 * without early exit so timing cannot reveal which rotated token matched.
 */
class DefaultBackendBootstrapSecretVerifier(
    activeSecrets: List<String>,
) : BackendBootstrapSecretVerifier {
    private val normalizedSecrets: List<ByteArray> =
        activeSecrets
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { it.toByteArray(Charsets.UTF_8) }

    override fun verifyOrThrow(providedSecret: String?) {
        val candidate = providedSecret?.trim().orEmpty()
        if (normalizedSecrets.isEmpty() || candidate.isEmpty()) {
            throw unauthorized()
        }
        val candidateBytes = candidate.toByteArray(Charsets.UTF_8)
        var matched = false
        for (secretBytes in normalizedSecrets) {
            if (MessageDigest.isEqual(secretBytes, candidateBytes)) {
                matched = true
            }
        }
        if (!matched) {
            throw unauthorized()
        }
    }

    private fun unauthorized(): FlagAccessException =
        FlagAccessException(
            FlagAccessError.Unauthorized(
                safeMessage = "Backend bootstrap access requires valid credentials.",
            ),
        )
}
