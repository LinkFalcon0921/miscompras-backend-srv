package com.miscompras.backend.di

import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.CacheEngineConfig
import com.miscompras.backend.contracts.realtime.RoomEventBroadcaster
import com.miscompras.backend.infrastructure.cache.DefaultRedisCacheStore
import com.miscompras.backend.realtime.DefaultRedisRoomEventBroadcaster
import io.lettuce.core.RedisClient
import org.koin.dsl.module

val redisModule =
    module {
        single<RedisClient> {
            when (val cache = get<AppConfig>().cache) {
                is CacheEngineConfig.Redis -> RedisClient.create(cache.url)
                is CacheEngineConfig.InMemory ->
                    error("InMemory cache adapter is not yet registered. Configure REDIS_URL for Redis cache.")
            }
        }
        single<CacheStore> { DefaultRedisCacheStore(get()) }
        single<RoomEventBroadcaster> { DefaultRedisRoomEventBroadcaster(get()) }
    }
