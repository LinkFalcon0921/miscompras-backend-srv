package com.miscompras.backend.di

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.BackendFeatureFlag
import com.miscompras.backend.contracts.config.CacheEngineConfig
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.contracts.health.HealthCheckPort
import com.miscompras.backend.contracts.persistence.DatabaseLifecycle
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.infrastructure.cache.DefaultNoOpCacheStore
import com.miscompras.backend.infrastructure.cache.DefaultRedisCacheStore
import com.miscompras.backend.infrastructure.health.DefaultHealthCheckPort
import com.miscompras.backend.realtime.DefaultNoOpRoomEventBroadcaster
import com.miscompras.backend.realtime.DefaultRedisRoomEventBroadcaster
import io.lettuce.core.RedisClient
import org.koin.dsl.module

val redisModule =
    module {
        single<RedisClient> {
            when (val cache = get<AppConfig>().cache) {
                is CacheEngineConfig.Redis -> RedisClient.create(cache.url)
                is CacheEngineConfig.InMemory ->
                    error("RedisClient is unavailable when CACHE_ENGINE=in-memory.")
            }
        }
        single<CacheStore> {
            val flags = get<FeatureFlagProvider>()
            val cacheConfig = get<AppConfig>().cache
            if (!flags.isEnabled(BackendFeatureFlag.CACHE_ENABLED) || cacheConfig is CacheEngineConfig.InMemory) {
                DefaultNoOpCacheStore()
            } else {
                DefaultRedisCacheStore(get())
            }
        }
        single<RoomEventBroadcaster> {
            val flags = get<FeatureFlagProvider>()
            val cacheConfig = get<AppConfig>().cache
            if (!flags.isEnabled(BackendFeatureFlag.SSE_REALTIME_ENABLED) || cacheConfig is CacheEngineConfig.InMemory) {
                DefaultNoOpRoomEventBroadcaster()
            } else {
                DefaultRedisRoomEventBroadcaster(get())
            }
        }
        single<HealthCheckPort> {
            DefaultHealthCheckPort(
                checkables = listOf(get<DatabaseLifecycle>(), get<CacheStore>()),
            )
        }
    }
