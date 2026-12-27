package com.miscompras.backend.di

import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.JwtMode
import com.miscompras.backend.contracts.security.AuthProviderManager
import com.miscompras.backend.contracts.security.TokenIssuer
import com.miscompras.backend.contracts.security.TokenService
import com.miscompras.backend.contracts.security.TokenVerifier
import com.miscompras.backend.infrastructure.auth.DefaultAuthProviderManager
import com.miscompras.backend.infrastructure.auth.LocalHmacAuthStrategy
import com.miscompras.backend.infrastructure.auth.RauthyJwksAuthStrategy
import com.miscompras.backend.infrastructure.security.DefaultJwksJwtVerifierProvider
import com.miscompras.backend.infrastructure.security.DefaultJwksTokenVerifier
import com.miscompras.backend.infrastructure.security.DefaultJwtTokenService
import com.miscompras.backend.infrastructure.security.JwtVerifierProvider
import org.koin.dsl.binds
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

        single<TokenVerifier> {
            val jwtConfig = get<AppConfig>().jwt
            when (jwtConfig.mode) {
                JwtMode.HMAC ->
                    (get<JwtVerifierProvider>() as? TokenService)
                        ?: DefaultJwtTokenService(
                            config = jwtConfig,
                            clockProvider = get<ClockProvider>(),
                            idGenerator = get<IdGenerator>(),
                        )

                JwtMode.JWKS ->
                    DefaultJwksTokenVerifier(
                        config = jwtConfig,
                        verifierProvider = get<JwtVerifierProvider>(),
                    )
            }
        }

        single<TokenService> {
            val jwtConfig = get<AppConfig>().jwt
            check(jwtConfig.mode == JwtMode.HMAC) {
                "TokenService (issuance) is unavailable in JWKS mode; inject TokenVerifier instead."
            }
            (get<JwtVerifierProvider>() as? TokenService)
                ?: DefaultJwtTokenService(
                    config = jwtConfig,
                    clockProvider = get<ClockProvider>(),
                    idGenerator = get<IdGenerator>(),
                )
        } binds arrayOf(TokenIssuer::class)

        single<AuthProviderManager> {
            val appConfig = get<AppConfig>()
            val tokenVerifier = get<TokenVerifier>()
            val strategies =
                when (appConfig.jwt.mode) {
                    JwtMode.HMAC -> listOf(LocalHmacAuthStrategy(tokenVerifier = tokenVerifier))
                    JwtMode.JWKS -> listOf(RauthyJwksAuthStrategy(tokenVerifier = tokenVerifier))
                }
            DefaultAuthProviderManager(
                activeKind = appConfig.authProvider,
                strategies = strategies,
            )
        }
    }
