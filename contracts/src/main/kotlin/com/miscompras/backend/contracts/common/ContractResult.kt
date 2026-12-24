package com.miscompras.backend.contracts.common

/**
 * Explicit, library-agnostic outcome envelope for port operations that prefer typed errors
 * over throwing unchecked infrastructure exceptions.
 */
sealed interface ContractResult<out T, out E> {
    data class Success<out T>(
        val value: T,
    ) : ContractResult<T, Nothing>

    data class Failure<out E>(
        val error: E,
    ) : ContractResult<Nothing, E>

    val isSuccess: Boolean
        get() = this is Success

    val isFailure: Boolean
        get() = this is Failure

    fun getOrNull(): T? =
        when (this) {
            is Success -> value
            is Failure -> null
        }

    fun errorOrNull(): E? =
        when (this) {
            is Success -> null
            is Failure -> error
        }
}

/**
 * Canonical, vendor-agnostic infrastructure failure taxonomy shared across persistence,
 * cache, realtime, and external service adapters.
 */
sealed interface InfrastructureError {
    val message: String
    val retryable: Boolean

    data class Unavailable(
        val component: String,
        override val message: String,
        override val retryable: Boolean = true,
    ) : InfrastructureError

    data class Timeout(
        val component: String,
        val operation: String,
        override val message: String,
        override val retryable: Boolean = true,
    ) : InfrastructureError

    data class Conflict(
        val resource: String,
        override val message: String,
        override val retryable: Boolean = false,
    ) : InfrastructureError

    data class SerializationFailure(
        override val message: String,
        override val retryable: Boolean = false,
    ) : InfrastructureError

    data class Unexpected(
        override val message: String,
        override val retryable: Boolean = false,
    ) : InfrastructureError
}
