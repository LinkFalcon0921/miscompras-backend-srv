package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.common.ValidationResult
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.PolicyDecision
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class DefaultZeroKnowledgeGuardSpec :
    DescribeSpec({
        fun fakeFlags(overrides: Map<String, Boolean> = emptyMap()): FeatureFlagProvider =
            object : FeatureFlagProvider {
                override fun isEnabled(flag: BackendFeatureFlag): Boolean = overrides[flag.wireKey] ?: flag.defaultEnabled

                override fun isEnabled(
                    flagKey: String,
                    default: Boolean,
                ): Boolean = overrides[flagKey] ?: default

                override fun snapshot(): Map<String, Boolean> = overrides
            }

        val permissiveCoreValidator =
            object : EnvelopeValidator {
                override fun validate(envelope: EncryptedEnvelope): PolicyDecision = PolicyDecision.Allowed

                override fun validateMediaBlobSize(byteLength: Long): PolicyDecision =
                    if (byteLength in 1L..10_485_760L) {
                        PolicyDecision.Allowed
                    } else {
                        PolicyDecision.Denied(ApiErrorCode.PAYLOAD_BYTE_LIMIT_EXCEEDED, "Too large")
                    }
            }

        describe("DefaultZeroKnowledgeGuard") {
            it("enforces E2EE_STRICT_AAD_REQUIRED and CLOUD_MEDIA_BACKUP_ENABLED dynamically") {
                val envelopeWithoutAad =
                    EncryptedEnvelope(
                        keyVersion = 1,
                        algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                        nonce = "nonce",
                        ciphertext = "cipher",
                        byteLength = 128,
                        schemaVersion = 1,
                        aad = null,
                    )

                val relaxedGuard = DefaultZeroKnowledgeGuard(permissiveCoreValidator, fakeFlags())
                relaxedGuard.validateEnvelope(envelopeWithoutAad).isAllowed.shouldBeTrue()
                val backupDenied =
                    relaxedGuard.validateMediaUpload(1024L).shouldBeInstanceOf<PolicyDecision.Denied>()
                backupDenied.errorCode shouldBe ApiErrorCode.CLOUD_BACKUP_DISABLED

                val strictGuard =
                    DefaultZeroKnowledgeGuard(
                        permissiveCoreValidator,
                        fakeFlags(
                            mapOf(
                                BackendFeatureFlag.E2EE_STRICT_AAD_REQUIRED.wireKey to true,
                                BackendFeatureFlag.CLOUD_MEDIA_BACKUP_ENABLED.wireKey to true,
                            ),
                        ),
                    )
                val aadDenied =
                    strictGuard.validateEnvelope(envelopeWithoutAad).shouldBeInstanceOf<PolicyDecision.Denied>()
                aadDenied.errorCode shouldBe ApiErrorCode.INVALID_ENCRYPTED_ENVELOPE

                strictGuard.validateEnvelope(envelopeWithoutAad.copy(aad = "room-1:card-1")).isAllowed.shouldBeTrue()
                strictGuard.validateMediaUpload(1_073_741_824L).isAllowed.shouldBeFalse()
                strictGuard.validateMediaUpload(Long.MAX_VALUE).isAllowed.shouldBeFalse()
            }

            it("rejects forbidden plaintext metadata keys") {
                val guard = DefaultZeroKnowledgeGuard(permissiveCoreValidator, fakeFlags())
                guard.validateMetadataKeys(mapOf("room_id" to "r1", "version" to "1")).isValid.shouldBeTrue()
                val invalid =
                    guard
                        .validateMetadataKeys(mapOf("room_id" to "r1", "Room_Key" to "leak", "plaintext" to "x"))
                        .shouldBeInstanceOf<ValidationResult.Invalid>()
                invalid.violations shouldHaveSize 2
            }
        }
    })
