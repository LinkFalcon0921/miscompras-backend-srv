package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.backend.contracts.common.AppError
import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.contracts.common.InfrastructureError
import com.miscompras.backend.contracts.common.ValidationViolation
import com.miscompras.core.contracts.ApiErrorCode
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.slf4j.LoggerFactory
import java.sql.SQLException

/**
 * Translates JDBC / Exposed SQL exceptions (both SQLite/Turso and PostgreSQL) into safe,
 * typed [BackendDomainException] instances without ever leaking table names, column names,
 * constraint identifiers, or raw SQL strings.
 */
object SqlExceptionMapper {
    private val logger = LoggerFactory.getLogger(SqlExceptionMapper::class.java)

    private const val PG_UNIQUE_VIOLATION = "23505"
    private const val PG_FOREIGN_KEY_VIOLATION = "23503"
    private const val PG_CHECK_VIOLATION = "23514"
    private const val PG_NOT_NULL_VIOLATION = "23502"

    private const val SQLITE_CONSTRAINT = 19
    private const val SQLITE_CONSTRAINT_CHECK = 275
    private const val SQLITE_CONSTRAINT_FOREIGNKEY = 787
    private const val SQLITE_CONSTRAINT_NOTNULL = 1299
    private const val SQLITE_CONSTRAINT_PRIMARYKEY = 1555
    private const val SQLITE_CONSTRAINT_UNIQUE = 2067

    inline fun <T> runMapped(block: () -> T): T =
        try {
            block()
        } catch (ex: ExposedSQLException) {
            throw toDomainException(ex)
        } catch (ex: SQLException) {
            throw toDomainException(ex)
        }

    fun toDomainException(ex: Throwable): BackendDomainException {
        val sqlEx = unwrapSqlException(ex)
        val sqlState = sqlEx?.sqlState
        val errorCode = sqlEx?.errorCode ?: -1
        val rawMessage = sqlEx?.message.orEmpty()

        val appError = mapToAppError(sqlState = sqlState, errorCode = errorCode, rawMessage = rawMessage)
        logger.error(
            "SQL exception translated [sqlState={}, errorCode={}, mappedCode={}, httpStatus={}]",
            sqlState,
            errorCode,
            appError.errorCode,
            appError.httpStatus,
        )
        return BackendDomainException(
            errorCode = appError.errorCode,
            httpStatus = appError.httpStatus,
            message = appError.message,
            retryable = appError.retryable,
            details = appError.details,
            cause = ex,
        )
    }

    internal fun mapToAppError(
        sqlState: String?,
        errorCode: Int,
        rawMessage: String = "",
    ): AppError =
        when {
            sqlState == PG_UNIQUE_VIOLATION ||
                errorCode == SQLITE_CONSTRAINT_UNIQUE ||
                errorCode == SQLITE_CONSTRAINT_PRIMARYKEY ->
                AppError.Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                    message = "A conflicting resource already exists.",
                )

            sqlState == PG_FOREIGN_KEY_VIOLATION ||
                errorCode == SQLITE_CONSTRAINT_FOREIGNKEY ->
                AppError.Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                    message = "The requested operation violates a resource reference constraint.",
                )

            sqlState == PG_CHECK_VIOLATION ||
                sqlState == PG_NOT_NULL_VIOLATION ||
                errorCode == SQLITE_CONSTRAINT_CHECK ||
                errorCode == SQLITE_CONSTRAINT_NOTNULL ->
                AppError.Validation(
                    violations =
                        listOf(
                            ValidationViolation(
                                field = "payload",
                                code = "CONSTRAINT_VIOLATION",
                                message = "One or more fields violate domain invariants.",
                            ),
                        ),
                )

            errorCode == SQLITE_CONSTRAINT ->
                classifyGenericSqliteConstraint(rawMessage)

            else ->
                AppError.Infrastructure(
                    cause = InfrastructureError.Unexpected(message = "Database operation failed."),
                )
        }

    private fun classifyGenericSqliteConstraint(rawMessage: String): AppError {
        val upper = rawMessage.uppercase()
        return when {
            upper.contains("UNIQUE") || upper.contains("PRIMARY KEY") ->
                AppError.Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                    message = "A conflicting resource already exists.",
                )

            upper.contains("FOREIGN KEY") ->
                AppError.Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                    message = "The requested operation violates a resource reference constraint.",
                )

            upper.contains("CHECK") || upper.contains("NOT NULL") ->
                AppError.Validation(
                    violations =
                        listOf(
                            ValidationViolation(
                                field = "payload",
                                code = "CONSTRAINT_VIOLATION",
                                message = "One or more fields violate domain invariants.",
                            ),
                        ),
                )

            else ->
                AppError.Conflict(
                    errorCode = ApiErrorCode.IDEMPOTENCY_CONFLICT,
                    message = "A database constraint conflict occurred.",
                )
        }
    }

    private fun unwrapSqlException(ex: Throwable): SQLException? =
        when (ex) {
            is ExposedSQLException -> ex.cause as? SQLException ?: ex
            is SQLException -> ex
            else -> ex.cause as? SQLException
        }
}
