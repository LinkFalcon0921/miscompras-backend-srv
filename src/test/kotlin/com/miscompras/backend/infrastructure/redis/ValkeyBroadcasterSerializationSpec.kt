package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.realtime.RoomBroadcastMessage
import com.miscompras.core.contracts.RealtimeEventEnvelope
import com.miscompras.core.models.DefaultEncryptionAlgorithms
import com.miscompras.core.models.EncryptedEnvelope
import com.miscompras.core.models.createCoreJson
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class ValkeyBroadcasterSerializationSpec :
    DescribeSpec({
        val json = createCoreJson()

        describe("RoomBroadcastMessage JSON round-trip with createCoreJson()") {
            it("serializes and deserializes all 3 subtypes using RoomBroadcastMessage.serializer()") {
                val timelineEvent =
                    RoomBroadcastMessage.TimelineEvent(
                        envelope =
                            RealtimeEventEnvelope(
                                eventId = "evt-ser-1",
                                roomId = "room-ser-1",
                                sequenceNumber = 42L,
                                action = "CARD_CREATED",
                                encryptedPayload =
                                    EncryptedEnvelope(
                                        keyVersion = 1,
                                        algorithm = DefaultEncryptionAlgorithms.AES_256_GCM,
                                        nonce = "nonce-ser",
                                        ciphertext = "cipher-ser",
                                        byteLength = 32,
                                        schemaVersion = 1,
                                    ),
                                occurredAtEpochMs = 1_750_000_000_000L,
                            ),
                    )
                val memberRevoked =
                    RoomBroadcastMessage.MemberRevoked(
                        roomId = "room-ser-1",
                        revokedUserId = "user-revoked-1",
                        occurredAtEpochMs = 1_750_000_001_000L,
                    )
                val roomDeleted =
                    RoomBroadcastMessage.RoomDeleted(
                        roomId = "room-ser-1",
                        occurredAtEpochMs = 1_750_000_002_000L,
                    )

                val encodedTimeline = json.encodeToString(RoomBroadcastMessage.serializer(), timelineEvent)
                encodedTimeline shouldContain "timeline_event"
                json.decodeFromString(RoomBroadcastMessage.serializer(), encodedTimeline) shouldBe timelineEvent

                val encodedRevoked = json.encodeToString(RoomBroadcastMessage.serializer(), memberRevoked)
                encodedRevoked shouldContain "member_revoked"
                json.decodeFromString(RoomBroadcastMessage.serializer(), encodedRevoked) shouldBe memberRevoked

                val encodedDeleted = json.encodeToString(RoomBroadcastMessage.serializer(), roomDeleted)
                encodedDeleted shouldContain "room_deleted"
                json.decodeFromString(RoomBroadcastMessage.serializer(), encodedDeleted) shouldBe roomDeleted
            }
        }
    })
