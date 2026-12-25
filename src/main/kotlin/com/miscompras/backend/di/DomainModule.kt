package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultCardService
import com.miscompras.backend.application.services.DefaultInviteService
import com.miscompras.backend.application.services.DefaultMemberService
import com.miscompras.backend.application.services.DefaultRoomService
import com.miscompras.backend.application.services.DefaultSettlementService
import com.miscompras.backend.application.services.DefaultTimelineService
import com.miscompras.backend.contracts.domain.CardService
import com.miscompras.backend.contracts.domain.InviteService
import com.miscompras.backend.contracts.domain.MemberService
import com.miscompras.backend.contracts.domain.RoomService
import com.miscompras.backend.contracts.domain.SettlementService
import com.miscompras.backend.contracts.domain.TimelineService
import org.koin.dsl.module

val domainModule =
    module {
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
            )
        }
        single<MemberService> {
            DefaultMemberService(
                transactionRunner = get(),
                memberRepository = get(),
                clockProvider = get(),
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
            )
        }
    }
