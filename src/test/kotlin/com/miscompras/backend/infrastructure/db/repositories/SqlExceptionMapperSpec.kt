package com.miscompras.backend.infrastructure.db.repositories

import com.miscompras.core.contracts.ApiErrorCode
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.sql.SQLException

class SqlExceptionMapperSpec :
    DescribeSpec({
        val mapper = DefaultSqlExceptionMapper()

        describe("DefaultSqlExceptionMapper dual PostgreSQL + SQLite/Turso contention mapping") {
            it("maps PostgreSQL 40001 serialization failure and 40P01 deadlock to 503 SERVICE_UNAVAILABLE retryable") {
                listOf("40001", "40P01").forEach { sqlState ->
                    val ex =
                        mapper.toDomainException(
                            SQLException("ERROR: could not serialize access on table rooms", sqlState),
                        )
                    ex.httpStatus shouldBe 503
                    ex.errorCode shouldBe ApiErrorCode.SERVICE_UNAVAILABLE
                    ex.retryable.shouldBeTrue()
                    ex.message shouldNotContain "rooms"
                    ex.message shouldNotContain sqlState
                }
            }

            it("maps SQLite BUSY/LOCKED error codes and messages to 503 SERVICE_UNAVAILABLE retryable") {
                listOf(5, 6, 517).forEach { code ->
                    val ex =
                        mapper.toDomainException(
                            SQLException("SQLITE_BUSY on table cards", null, code),
                        )
                    ex.httpStatus shouldBe 503
                    ex.errorCode shouldBe ApiErrorCode.SERVICE_UNAVAILABLE
                    ex.retryable.shouldBeTrue()
                    ex.message shouldNotContain "cards"
                }

                listOf(
                    "[SQLITE_BUSY] The database file is locked",
                    "[SQLITE_LOCKED] database table is locked",
                    "database is locked",
                ).forEach { msg ->
                    val ex = mapper.toDomainException(SQLException(msg, null, 0))
                    ex.httpStatus shouldBe 503
                    ex.errorCode shouldBe ApiErrorCode.SERVICE_UNAVAILABLE
                    ex.retryable.shouldBeTrue()
                    ex.message shouldNotContain "SQLITE"
                }
            }
        }
    })
