package com.miscompras.backend.di

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.infrastructure.security.DefaultJwksJwtVerifierProvider
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import com.miscompras.backend.infrastructure.security.UnsupportedJwksTokenService
import org.koin.dsl.module

val securityModule =
    module {
        single<JwtVerifierProvider> {
            val jwtConfig = get<AppConfig>().jwt
            when (jwtConfig.mode) {
                JwtMode.HMAC ->
                    DefaultJwtTokenService(
                        config = jwtConfig,
                        clockProvider = get<ClockProvider>(),
                        idGenerator = get<IdGenerator>(),
                    )

                JwtMode.JWKS ->
                    DefaultJwksJwtVerifierProvider(
                        config = jwtConfig,
                        clockProvider = get<ClockProvider>(),
                    )
            }
        }

        single<TokenService> {
            val jwtConfig = get<AppConfig>().jwt
            when (jwtConfig.mode) {
                JwtMode.HMAC ->
                    (get<JwtVerifierProvider>() as? DefaultJwtTokenService)
                        ?: DefaultJwtTokenService(
                            config = jwtConfig,
                            clockProvider = get<ClockProvider>(),
                            idGenerator = get<IdGenerator>(),
                        )

                JwtMode.JWKS ->
                    UnsupportedJwksTokenService(
                        config = jwtConfig,
                        verifierProvider = get<JwtVerifierProvider>(),
                    )
            }
        }
    }
