package com.miscompras.backend.contracts.common

/**
 * Single field-level or invariant-level validation violation.
 *
 * @property field Logical field, header, or invariant path (e.g. `"envelope.aad"`, `"page.limit"`).
 * @property code Machine-readable violation identifier (e.g. `"REQUIRED"`, `"OUT_OF_RANGE"`).
 * @property message Human-readable safe explanation (never includes secrets or plaintext E2EE data).
 */
data class ValidationViolation(
    val field: String,
    val code: String,
    val message: String,
) {
    init {
        require(field.isNotBlank()) { "ValidationViolation.field must not be blank." }
        require(code.isNotBlank()) { "ValidationViolation.code must not be blank." }
        require(message.isNotBlank()) { "ValidationViolation.message must not be blank." }
    }
}

/**
 * Pure, composable outcome of validating inputs or business invariants without throwing exceptions.
 */
sealed interface ValidationResult {
    val isValid: Boolean
        get() = this is Valid

    data object Valid : ValidationResult

    data class Invalid(
        val violations: List<ValidationViolation>,
    ) : ValidationResult {
        init {
            require(violations.isNotEmpty()) { "ValidationResult.Invalid requires at least one violation." }
        }

        fun toAppError(httpStatus: Int = 422): AppError.Validation = AppError.Validation(violations = violations, httpStatus = httpStatus)
    }

    companion object {
        /** Combines multiple [ValidationResult] instances, accumulating all violations if any failed. */
        fun combine(vararg results: ValidationResult): ValidationResult = combine(results.toList())

        /** Combines a list of [ValidationResult] instances, accumulating all violations if any failed. */
        fun combine(results: Iterable<ValidationResult>): ValidationResult {
            val allViolations = results.filterIsInstance<Invalid>().flatMap { it.violations }
            return if (allViolations.isEmpty()) Valid else Invalid(allViolations)
        }
    }
}
