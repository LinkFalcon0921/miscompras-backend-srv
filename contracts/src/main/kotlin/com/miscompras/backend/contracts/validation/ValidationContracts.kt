package com.miscompras.backend.contracts.validation

import com.miscompras.backend.contracts.common.ValidationResult
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.PolicyDecision
import com.miscompras.core.models.EncryptedEnvelope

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
