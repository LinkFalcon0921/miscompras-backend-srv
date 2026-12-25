package com.miscompras.backend.contracts.common

import com.miscompras.core.models.ValidationViolation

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
