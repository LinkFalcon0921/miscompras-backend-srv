package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultIdempotencyCoordinator
import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.FeatureFlagKeys
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
import com.miscompras.backend.flags.toFlagEnvironment
import com.miscompras.backend.infrastructure.health.DefaultCachingHealthCheckPort
import com.miscompras.backend.infrastructure.health.DefaultHealthCheckPort
import com.miscompras.backend.infrastructure.redis.DefaultCacheKeyBuilder
import com.miscompras.backend.infrastructure.redis.DefaultValkeyCacheStore
import com.miscompras.backend.infrastructure.redis.DefaultValkeyClientProvider
import com.miscompras.backend.infrastructure.redis.DefaultValkeyIdempotencyStore
import com.miscompras.backend.infrastructure.redis.DefaultValkeyRateLimitStore
import com.miscompras.backend.infrastructure.redis.DefaultValkeyRoomEventBroadcaster
import com.miscompras.backend.infrastructure.redis.InMemoryCacheStore
import com.miscompras.backend.infrastructure.redis.InMemoryIdempotencyStore
import com.miscompras.backend.infrastructure.redis.InMemoryRateLimitStore
import com.miscompras.backend.infrastructure.redis.InMemoryRoomEventBroadcaster
import com.miscompras.backend.infrastructure.redis.ValkeyClientProvider
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.models.FlagEvaluationContext
import com.miscompras.core.models.FlagPlatform
import com.miscompras.core.models.FlagValue
import org.koin.dsl.module

val redisModule =
    module {
        single<CacheKeyBuilder> {
            val appConfig = get<AppConfig>()
            DefaultCacheKeyBuilder(
                redisConfig = appConfig.redis,
                environment = appConfig.environment,
            )
        }

        single<ValkeyClientProvider> {
            val redisConfig = get<AppConfig>().redis
            check(redisConfig.enabled) {
                "ValkeyClientProvider is unavailable when REDIS_ENABLED=false."
            }
            DefaultValkeyClientProvider(redisConfig)
        }

        single<CacheStore> {
            val redisConfig = get<AppConfig>().redis
            if (redisConfig.enabled) {
                DefaultValkeyCacheStore(clientProvider = get())
            } else {
                InMemoryCacheStore(
                    clockProvider = get(),
                    maxEntries = redisConfig.inMemoryMaxEntries,
                )
            }
        }

        single<IdempotencyStore> {
            val redisConfig = get<AppConfig>().redis
            if (redisConfig.enabled) {
                DefaultValkeyIdempotencyStore(
                    clientProvider = get(),
                    keyBuilder = get(),
                    clockProvider = get(),
                )
            } else {
                InMemoryIdempotencyStore(
                    keyBuilder = get(),
                    clockProvider = get(),
                )
            }
        }

        single<RoomEventBroadcaster> {
            val redisConfig = get<AppConfig>().redis
            if (redisConfig.enabled) {
                DefaultValkeyRoomEventBroadcaster(
                    clientProvider = get(),
                    keyBuilder = get(),
                )
            } else {
                InMemoryRoomEventBroadcaster(keyBuilder = get())
            }
        }

        single<DistributedRateLimitStore> {
            val redisConfig = get<AppConfig>().redis
            if (redisConfig.enabled) {
                DefaultValkeyRateLimitStore(
                    clientProvider = get(),
                    keyBuilder = get(),
                )
            } else {
                InMemoryRateLimitStore(
                    keyBuilder = get(),
                    clockProvider = get(),
                )
            }
        }

        single<IdempotencyCoordinator> {
            DefaultIdempotencyCoordinator(
                idempotencyStore = get(),
                redisConfig = get<AppConfig>().redis,
                clockProvider = get(),
                idGenerator = get(),
            )
        }

        single<HealthCheckPort> {
            val delegate =
                DefaultHealthCheckPort(
                    checkables = listOf(get<DatabaseLifecycle>(), get<CacheStore>()),
                )
            val appConfig = get<AppConfig>()
            val configSource = get<ConfigSource>()
            val flagEvaluator = get<FeatureFlagEvaluator>()
            val flagProvider = get<FlagProviderLink>()
            val envKeyMapper = get<FlagEnvironmentKeyMapper>()
            val backendContext =
                FlagEvaluationContext(
                    platform = FlagPlatform.BACKEND,
                    environment = envKeyMapper.toFlagEnvironment(appConfig.environment),
                )
            val envDefaultTtlMs =
                configSource
                    .get(
                        propertyKey = DefaultCachingHealthCheckPort.TTL_FLAG_KEY,
                        envKey = DefaultCachingHealthCheckPort.TTL_ENV_KEY,
                    )?.toLongOrNull()
                    ?.coerceAtLeast(0L)
                    ?: DefaultCachingHealthCheckPort.DEFAULT_TTL_MS
            DefaultCachingHealthCheckPort(
                delegate = delegate,
                clockProvider = get(),
                isCacheEnabled = {
                    flagEvaluator.evaluateBoolean(
                        key = FeatureFlagKeys.HEALTH_READINESS_CACHE_ENABLED.propertyKey,
                        context = backendContext,
                        defaultValue = FeatureFlagKeys.HEALTH_READINESS_CACHE_ENABLED.defaultEnabled,
                    )
                },
                ttlMsProvider = {
                    val dynamic = flagProvider.evaluate(DefaultCachingHealthCheckPort.TTL_FLAG_KEY, backendContext)
                    when (dynamic) {
                        is FlagValue.LongValue -> dynamic.value.coerceAtLeast(0L)
                        is FlagValue.StringValue ->
                            dynamic.value
                                .trim()
                                .toLongOrNull()
                                ?.coerceAtLeast(0L) ?: envDefaultTtlMs
                        else -> envDefaultTtlMs
                    }
                },
            )
        }
    }
