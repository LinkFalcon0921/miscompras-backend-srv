package com.miscompras.backend.errors

import com.miscompras.backend.contracts.common.BackendDomainException
import com.miscompras.backend.infrastructure.db.repositories.DefaultSqlExceptionMapper
import com.miscompras.core.contracts.ApiErrorCode
import com.miscompras.core.contracts.ApiHeaders
import com.miscompras.core.contracts.ErrorCategory
import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.StandardErrorCodes
import com.miscompras.core.contracts.StandardErrorResponse
import com.miscompras.core.contracts.toErrorCategory
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedWriteChannelException
import io.lettuce.core.RedisCommandTimeoutException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.util.concurrent.atomic.AtomicInteger

class ErrorHandlerChainSpec :
    DescribeSpec({
        val chain = DefaultErrorHandlerChainFactory(DefaultSqlExceptionMapper()).create()
        val json = createCoreJson()
        val ctx = ErrorHandlingContext(requestId = "req-cor-123", method = "POST", path = "/v1/rooms")

        describe("Chain of Responsibility precedence and short-circuiting") {
            it("short-circuits on the first matching link and never invokes downstream links") {
                val downstreamCalls = AtomicInteger(0)
                val spyLink =
                    object : ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>() {
                        override fun tryHandle(
                            cause: Throwable,
                            context: ErrorHandlingContext,
                        ): ErrorHandlingOutcome? {
                            downstreamCalls.incrementAndGet()
                            return null
                        }
                    }

                val customChain =
                    ErrorHandlerChainLink.link(
                        RateLimitErrorHandler(),
                        spyLink,
                        DefaultFallbackErrorHandler(),
                    )

                val ex =
                    BackendDomainException(
                        errorCode = ApiErrorCode.RATE_LIMIT_EXCEEDED,
                        httpStatus = 429,
                        message = "Too many requests.",
                        details = mapOf("retryAfterSeconds" to "45"),
                    )
                val outcome = customChain.handle(ex, ctx).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()

                outcome.httpStatus shouldBe 429
                outcome.body.code shouldBe StandardErrorCodes.RATE_LIMIT_EXCEEDED
                outcome.body.category shouldBe ApiErrorCode.RATE_LIMIT_EXCEEDED.toErrorCategory()
                outcome.body.retryAfterSeconds shouldBe 45L
                outcome.headers[ApiHeaders.RETRY_AFTER] shouldBe "45"
                downstreamCalls.get() shouldBe 0
            }
        }

        describe("SseClientDisconnectErrorHandler") {
            it("returns SilentDisconnect for ClosedWriteChannelException and ChannelWriteException") {
                chain.handle(ClosedWriteChannelException(), ctx) shouldBe ErrorHandlingOutcome.SilentDisconnect
                chain.handle(ChannelWriteException("write failed", IOException("Broken pipe")), ctx) shouldBe
                    ErrorHandlingOutcome.SilentDisconnect
            }
        }

        describe("Specialized domain, SQL, and dependency handlers") {
            it("maps auth, validation, conflict, not-found, SQL, and transient dependency errors accurately") {
                val authOutcome =
                    chain
                        .handle(
                            BackendDomainException(ApiErrorCode.FORBIDDEN, 403, "Forbidden."),
                            ctx,
                        ).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                authOutcome.httpStatus shouldBe 403
                authOutcome.body.code shouldBe StandardErrorCodes.FORBIDDEN
                authOutcome.body.category shouldBe ErrorCategory.AUTH

                val validationOutcome =
                    chain
                        .handle(
                            BackendDomainException(
                                errorCode = ApiErrorCode.VALIDATION_ERROR,
                                httpStatus = 422,
                                message = "Invalid field.",
                                details = mapOf("field" to "limit", "encryptedEnvelope" to "secret-cipher"),
                            ),
                            ctx,
                        ).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                validationOutcome.httpStatus shouldBe 422
                validationOutcome.body.code shouldBe StandardErrorCodes.VALIDATION_ERROR
                validationOutcome.body.category shouldBe ErrorCategory.VALIDATION
                validationOutcome.body.details["field"] shouldBe "limit"
                validationOutcome.body.details shouldNotContainKey "encryptedEnvelope"

                val serializationOutcome =
                    chain
                        .handle(SerializationException("internal serializer detail"), ctx)
                        .shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                serializationOutcome.httpStatus shouldBe 400
                serializationOutcome.body.code shouldBe ApiErrorCode.INVALID_PAYLOAD.name
                serializationOutcome.body.message shouldNotContain "serializer"

                val conflictOutcome =
                    chain
                        .handle(
                            BackendDomainException(ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT, 409, "Version mismatch."),
                            ctx,
                        ).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                conflictOutcome.httpStatus shouldBe 409
                conflictOutcome.body.code shouldBe StandardErrorCodes.OPTIMISTIC_LOCK_CONFLICT
                conflictOutcome.body.category shouldBe ApiErrorCode.OPTIMISTIC_LOCK_CONFLICT.toErrorCategory()

                val notFoundOutcome =
                    chain
                        .handle(
                            BackendDomainException(ApiErrorCode.NOT_FOUND, 404, "Room not found."),
                            ctx,
                        ).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                notFoundOutcome.httpStatus shouldBe 404
                notFoundOutcome.body.code shouldBe StandardErrorCodes.NOT_FOUND
                notFoundOutcome.body.category shouldBe ErrorCategory.NOT_FOUND

                val sqlOutcome =
                    chain
                        .handle(
                            SQLException("duplicate key uq_room_members", "23505"),
                            ctx,
                        ).shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                sqlOutcome.httpStatus shouldBe 409
                sqlOutcome.body.code shouldBe StandardErrorCodes.IDEMPOTENCY_CONFLICT
                sqlOutcome.body.message shouldNotContain "uq_room_members"

                val valkeyOutcome =
                    chain
                        .handle(RedisCommandTimeoutException("Valkey timed out"), ctx)
                        .shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                valkeyOutcome.httpStatus shouldBe 503
                valkeyOutcome.body.code shouldBe StandardErrorCodes.SERVICE_UNAVAILABLE
                valkeyOutcome.body.category shouldBe ErrorCategory.DEPENDENCY

                val hikariOutcome =
                    chain
                        .handle(SQLTransientConnectionException("Pool exhausted"), ctx)
                        .shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()
                hikariOutcome.httpStatus shouldBe 503
                hikariOutcome.body.code shouldBe StandardErrorCodes.SERVICE_UNAVAILABLE
            }
        }

        describe("DefaultFallbackErrorHandler and snake_case JSON serialization") {
            it("maps unknown RuntimeException to 500 INTERNAL_ERROR with Zero-Knowledge message") {
                val outcome =
                    chain
                        .handle(RuntimeException("raw secret db password leak"), ctx)
                        .shouldBeInstanceOf<ErrorHandlingOutcome.HttpError>()

                outcome.httpStatus shouldBe 500
                outcome.logSeverity shouldBe ErrorLogSeverity.ERROR
                outcome.body.code shouldBe StandardErrorCodes.INTERNAL_ERROR
                outcome.body.category shouldBe ErrorCategory.INTERNAL
                outcome.body.requestId shouldBe "req-cor-123"
                outcome.body.message shouldNotContain "raw secret"
                outcome.body.message shouldNotContain "password"
            }

            it("serializes StandardErrorResponse using snake_case fields (request_id, retry_after_seconds)") {
                val response =
                    StandardErrorResponse(
                        code = StandardErrorCodes.RATE_LIMIT_EXCEEDED,
                        category = ApiErrorCode.RATE_LIMIT_EXCEEDED.toErrorCategory(),
                        message = "Rate limit exceeded.",
                        requestId = "req-snake-1",
                        retryAfterSeconds = 30L,
                        details = mapOf("bucket" to "AUTH_STRICT"),
                    )

                val encoded = json.encodeToString(response)
                encoded shouldContain "\"request_id\":\"req-snake-1\""
                encoded shouldContain "\"retry_after_seconds\":30"
                encoded shouldContain "\"code\":\"RATE_LIMIT_EXCEEDED\""
                encoded shouldContain "\"category\":\"RATE_LIMIT\""
            }
        }
    })
