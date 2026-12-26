package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultIdempotencyCoordinator
import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.domain.IdempotencyCoordinator
import com.miscompras.backend.contracts.domain.IdempotencyStore
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.contracts.security.DistributedRateLimitStore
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
            DefaultHealthCheckPort(
                checkables = listOf(get<DatabaseLifecycle>(), get<CacheStore>()),
            )
        }
    }
