package com.miscompras.backend.routes

import com.miscompras.backend.errors.isClientDisconnect
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedWriteChannelException
import kotlinx.coroutines.CancellationException
import java.io.IOException

class RoomSseDisconnectSpec :
    DescribeSpec({
        describe("Throwable.isClientDisconnect") {
            it("returns true for ClosedWriteChannelException and ChannelWriteException (including wrapped causes)") {
                ClosedWriteChannelException().isClientDisconnect().shouldBeTrue()
                ChannelWriteException("write failed", IOException("broken")).isClientDisconnect().shouldBeTrue()
                RuntimeException("wrapper", ClosedWriteChannelException()).isClientDisconnect().shouldBeTrue()
            }

            it("returns true for IOException with client disconnect messages") {
                IOException("Channel was cancelled").isClientDisconnect().shouldBeTrue()
                IOException("Broken pipe").isClientDisconnect().shouldBeTrue()
                IOException("Connection reset by peer").isClientDisconnect().shouldBeTrue()
                RuntimeException("wrapped", IOException("Broken pipe")).isClientDisconnect().shouldBeTrue()
            }

            it("returns false for unrelated server errors") {
                IllegalStateException("unexpected state").isClientDisconnect().shouldBeFalse()
                RuntimeException("boom").isClientDisconnect().shouldBeFalse()
                IOException("disk full").isClientDisconnect().shouldBeFalse()
            }
        }

        describe("sendSseEventHandlingDisconnect") {
            it("returns false cleanly on client channel disconnect without rethrowing") {
                val closedResult =
                    sendSseEventHandlingDisconnect(roomId = "room-1", userId = "user-1") {
                        throw ClosedWriteChannelException()
                    }
                closedResult.shouldBeFalse()

                val channelWriteResult =
                    sendSseEventHandlingDisconnect(roomId = "room-1", userId = "user-1") {
                        throw ChannelWriteException("cannot write", IOException("Broken pipe"))
                    }
                channelWriteResult.shouldBeFalse()
            }

            it("rethrows CancellationException") {
                shouldThrow<CancellationException> {
                    sendSseEventHandlingDisconnect(roomId = "room-1", userId = "user-1") {
                        throw CancellationException("coroutine cancelled")
                    }
                }
            }

            it("rethrows unexpected server exceptions") {
                shouldThrow<IllegalStateException> {
                    sendSseEventHandlingDisconnect(roomId = "room-1", userId = "user-1") {
                        throw IllegalStateException("serialization bug")
                    }
                }

                shouldThrow<RuntimeException> {
                    sendSseEventHandlingDisconnect(roomId = "room-1", userId = "user-1") {
                        throw RuntimeException("unexpected failure")
                    }
                }
            }
        }
    })
