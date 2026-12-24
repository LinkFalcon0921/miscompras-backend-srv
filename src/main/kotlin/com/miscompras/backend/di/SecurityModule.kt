package com.miscompras.backend.di

import com.miscompras.backend.config.AppConfig
import com.miscompras.backend.security.DefaultJwtTokenService
import com.miscompras.backend.security.TokenService
import org.koin.dsl.module

val securityModule =
    module {
        single<TokenService> { DefaultJwtTokenService(get<AppConfig>().jwt) }
    }
