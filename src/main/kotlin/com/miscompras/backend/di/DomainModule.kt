package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultCardEditLockService
import com.miscompras.backend.application.services.DefaultCardService
import com.miscompras.backend.application.services.DefaultInviteService
import com.miscompras.backend.application.services.DefaultMemberService
import com.miscompras.backend.application.services.DefaultRealtimePublisher
import com.miscompras.backend.application.services.DefaultRoomRealtimeService
import com.miscompras.backend.application.services.DefaultRoomService
import com.miscompras.backend.application.services.DefaultRoomSnapshotService
import com.miscompras.backend.application.services.DefaultSettlementService
import com.miscompras.backend.application.services.DefaultTimelineService
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.RoomSnapshotService
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.TimelineService
import com.miscompras.backend.contracts.realtime.CardEditLockService
import com.miscompras.backend.contracts.realtime.RealtimePublisherPort
import com.miscompras.backend.contracts.realtime.RoomRealtimeService
import org.koin.dsl.module

val domainModule =
    module {
        single<RealtimePublisherPort> {
            DefaultRealtimePublisher(
                roomEventBroadcaster = get(),
            )
        }
        single<RoomService> {
            DefaultRoomService(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                lifecyclePolicyValidator = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
            )
        }
        single<MemberService> {
            DefaultMemberService(
                transactionRunner = get(),
                memberRepository = get(),
                clockProvider = get(),
                realtimePublisher = get(),
            )
        }
        single<InviteService> {
            DefaultInviteService(
                transactionRunner = get(),
                inviteRepository = get(),
                memberRepository = get(),
                roomRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
            )
        }
        single<CardService> {
            DefaultCardService(
                transactionRunner = get(),
                cardRepository = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                lifecyclePolicyValidator = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
            )
        }
        single<TimelineService> {
            DefaultTimelineService(
                transactionRunner = get(),
                timelineRepository = get(),
                memberRepository = get(),
            )
        }
        single<SettlementService> {
            DefaultSettlementService(
                transactionRunner = get(),
                settlementRepository = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineRepository = get(),
                zeroKnowledgeGuard = get(),
                clockProvider = get(),
                idGenerator = get(),
                realtimePublisher = get(),
            )
        }
        single<CardEditLockService> {
            DefaultCardEditLockService(
                roomEventBroadcaster = get(),
                clockProvider = get(),
            )
        }
        single<RoomRealtimeService> {
            DefaultRoomRealtimeService(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                timelineService = get(),
                roomEventBroadcaster = get(),
                sseConfig = get<AppConfig>().sse,
                clockProvider = get(),
            )
        }
        single<RoomSnapshotService> {
            DefaultRoomSnapshotService(
                transactionRunner = get(),
                roomRepository = get(),
                memberRepository = get(),
                cardRepository = get(),
                settlementRepository = get(),
                clockProvider = get(),
            )
        }
    }
