package com.miscompras.backend.di

import com.miscompras.backend.config.AppConfig
import com.miscompras.backend.infrastructure.cache.CacheStore
import com.miscompras.backend.infrastructure.cache.DefaultRedisCacheStore
import com.miscompras.backend.realtime.DefaultRedisRoomEventBroadcaster
import com.miscompras.backend.realtime.RoomEventBroadcaster
import io.lettuce.core.RedisClient
import org.koin.dsl.module

val redisModule =
    module {
        single<RedisClient> { RedisClient.create(get<AppConfig>().redis.url) }
        single<CacheStore> { DefaultRedisCacheStore(get()) }
        single<RoomEventBroadcaster> { DefaultRedisRoomEventBroadcaster(get()) }
    }
