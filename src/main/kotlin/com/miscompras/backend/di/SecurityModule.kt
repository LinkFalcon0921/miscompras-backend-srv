package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.security.DefaultJwtTokenService
import com.miscompras.backend.security.JwtVerifierProvider
import org.koin.dsl.binds
import org.koin.dsl.module

val securityModule =
    module {
        single { DefaultJwtTokenService(get<AppConfig>().jwt) } binds
            arrayOf(TokenService::class, JwtVerifierProvider::class)
    }
