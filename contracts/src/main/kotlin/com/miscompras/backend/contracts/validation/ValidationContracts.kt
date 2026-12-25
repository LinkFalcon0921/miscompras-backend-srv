package com.miscompras.backend.contracts.validation

import com.miscompras.backend.contracts.common.ValidationResult
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.PolicyDecision
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.ValidationViolation

/**
 * Generic pure validator contract returning a composable [ValidationResult].
 */
fun interface ContractValidator<in T> {
    fun validate(input: T): ValidationResult
}

/**
 * Pure validator enforcing Zero-Knowledge E2EE boundary policies in the backend.
 *
 * Delegates structural envelope and media blob validation to `com.miscompras.core`'s
 * [EnvelopeValidator] and enforces backend-specific feature flags such as
 * [BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED] and [BackendFeatureFlag.CLOUD_MEDIA_BACKUP_ENABLED].
 */
interface ZeroKnowledgeGuard {
    /** Validates [envelope] metadata and optional strict-AAD policy without decrypting ciphertext. */
    fun validateEnvelope(envelope: EncryptedEnvelope): PolicyDecision

    /** Validates encrypted media upload size ([byteLength] in bytes) and cloud-backup feature flag. */
    fun validateMediaUpload(byteLength: Long): PolicyDecision

    /** Rejects metadata maps containing forbidden plaintext or sensitive keys. */
    fun validateMetadataKeys(metadata: Map<String, String>): ValidationResult
}

/**
 * Pure default implementation of [ZeroKnowledgeGuard] composed exclusively from Ring 0/Core contracts.
 */
class StandardZeroKnowledgeGuard(
    private val envelopeValidator: EnvelopeValidator,
    private val featureFlagProvider: FeatureFlagProvider,
) : ZeroKnowledgeGuard {
    override fun validateEnvelope(envelope: EncryptedEnvelope): PolicyDecision {
        val coreDecision = envelopeValidator.validate(envelope)
        if (!coreDecision.isAllowed) return coreDecision

        if (featureFlagProvider.isEnabled(BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED) && envelope.aad.isNullOrBlank()) {
            return PolicyDecision.Denied(
                errorCode = ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE,
                reason = "Envelope aad is required while E2EE_STRICT_AAD_REQUIRED is enabled.",
            )
        }
        return PolicyDecision.Allowed
    }

    override fun validateMediaUpload(byteLength: Long): PolicyDecision {
        if (!featureFlagProvider.isEnabled(BackendFeatureFlag.CLOUD_MEDIA_BACKUP_ENABLED)) {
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
