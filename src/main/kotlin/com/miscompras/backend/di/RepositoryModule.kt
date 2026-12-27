package com.miscompras.backend.di

import com.miscompras.backend.contracts.auth.DeviceBindingStore
import com.miscompras.backend.contracts.domain.CardRepository
import com.miscompras.backend.contracts.domain.InviteRepository
import com.miscompras.backend.contracts.domain.MemberRepository
import com.miscompras.backend.contracts.domain.RoomRepository
import com.miscompras.backend.contracts.domain.SettlementRepository
import com.miscompras.backend.contracts.domain.TimelineRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultCardRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultDeviceBindingStore
import com.miscompras.backend.infrastructure.db.repositories.DefaultInviteRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultMemberRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultRoomRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultSettlementRepository
import com.miscompras.backend.infrastructure.db.repositories.DefaultSqlExceptionMapper
import com.miscompras.backend.infrastructure.db.repositories.DefaultTimelineRepository
import com.miscompras.backend.infrastructure.db.repositories.SqlExceptionMapper
import org.koin.dsl.module

val repositoryModule =
    module {
        single<SqlExceptionMapper> { DefaultSqlExceptionMapper() }
        single<RoomRepository> { DefaultRoomRepository(sqlExceptionMapper = get()) }
        single<MemberRepository> { DefaultMemberRepository(sqlExceptionMapper = get()) }
        single<InviteRepository> { DefaultInviteRepository(sqlExceptionMapper = get()) }
        single<CardRepository> { DefaultCardRepository(sqlExceptionMapper = get()) }
        single<TimelineRepository> { DefaultTimelineRepository(sqlExceptionMapper = get()) }
        single<SettlementRepository> { DefaultSettlementRepository(sqlExceptionMapper = get()) }
        single<DeviceBindingStore> { DefaultDeviceBindingStore(sqlExceptionMapper = get()) }
    }
