package com.miscompras.backend.di

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import org.koin.dsl.binds
import org.koin.dsl.module

val securityModule =
    module {
        single {
            DefaultJwtTokenService(
                config = get<AppConfig>().jwt,
                clockProvider = get<ClockProvider>(),
                idGenerator = get<IdGenerator>(),
            )
        } binds arrayOf(TokenService::class, JwtVerifierProvider::class)
    }
