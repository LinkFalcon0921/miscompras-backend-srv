package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.ValidationResult
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.PolicyDecision
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.ValidationViolation

/**
 * Default implementation of [ZeroKnowledgeGuard] enforcing E2EE structural validation,
 * dynamic feature flags (`E2EE_STRICT_AAD_REQUIRED`, `CLOUD_MEDIA_BACKUP_ENABLED`) via
 * [ScopedFlagManager], and forbidden metadata key checks without ever decrypting ciphertext.
 */
class DefaultZeroKnowledgeGuard(
    private val envelopeValidator: EnvelopeValidator,
    private val backendFlags: ScopedFlagManager,
) : ZeroKnowledgeGuard {
    override fun validateEnvelope(envelope: EncryptedEnvelope): PolicyDecision {
        val coreDecision = envelopeValidator.validate(envelope)
        if (!coreDecision.isAllowed) return coreDecision

        val strictAad =
            backendFlags.isEnabled(
                key = BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.propertyKey,
                defaultValue = BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.defaultEnabled,
            )
        if (strictAad && envelope.aad.isNullOrBlank()) {
            return PolicyDecision.Denied(
                errorCode = ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE,
                reason = "Envelope aad is required while E2EE_STRICT_AAD_REQUIRED is enabled.",
            )
        }
        return PolicyDecision.Allowed
    }

    override fun validateMediaUpload(byteLength: Long): PolicyDecision {
        val mediaBackupEnabled =
            backendFlags.isEnabled(
                key = BackendFeatureFlag.CLOUD_MEDIA_BACKUP_ENABLED.propertyKey,
                defaultValue = BackendFeatureFlag.CLOUD_MEDIA_BACKUP_ENABLED.defaultEnabled,
            )
        if (!mediaBackupEnabled) {
            return PolicyDecision.Denied(
                errorCode = ApiErrorCode.CLOUD_BACKUP_DISABLED,
                reason = "Encrypted cloud media backup is currently disabled by feature flag.",
            )
        }
        return envelopeValidator.validateMediaBlobSize(byteLength)
    }

    override fun validateMetadataKeys(metadata: Map<String, String>): ValidationResult {
        val violations =
            metadata.keys
                .filter { key -> FORBIDDEN_METADATA_KEYS.any { forbidden -> key.equals(forbidden, ignoreCase = true) } }
                .map { key ->
                    ValidationViolation(
                        field = "metadata.$key",
                        code = "ZERO_KNOWLEDGE_VIOLATION",
                        message = "Metadata key '$key' is forbidden across the Zero-Knowledge boundary.",
                    )
                }
        return if (violations.isEmpty()) ValidationResult.Valid else ValidationResult.Invalid(violations)
    }

    companion object {
        val FORBIDDEN_METADATA_KEYS: Set<String> =
            setOf("plaintext", "password", "secret", "private_key", "room_key", "authorization", "jwt", "notes_plain")
    }
}
