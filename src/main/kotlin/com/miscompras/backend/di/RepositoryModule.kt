package com.miscompras.backend.di

import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.contracts.domain.InviteRepository
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultCardRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultInviteRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultMemberRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultRoomRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultSettlementRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultTimelineRepository
import org.koin.dsl.module

val repositoryModule =
    module {
        single<RoomRepository> { DefaultRoomRepository() }
        single<MemberRepository> { DefaultMemberRepository() }
        single<InviteRepository> { DefaultInviteRepository() }
        single<CardRepository> { DefaultCardRepository() }
        single<TimelineRepository> { DefaultTimelineRepository() }
        single<SettlementRepository> { DefaultSettlementRepository() }
    }
