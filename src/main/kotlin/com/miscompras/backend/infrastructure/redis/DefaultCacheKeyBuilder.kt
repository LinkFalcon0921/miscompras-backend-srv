package com.miscompras.backend.infrastructure.redis

import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.RedisConfig

/**
 * Default deterministic [CacheKeyBuilder] isolating Valkey/InMemory namespaces per key prefix
 * and deployment [AppEnvironment].
 */
class DefaultCacheKeyBuilder(
    private val keyPrefix: String,
    private val environment: AppEnvironment,
) : CacheKeyBuilder {
    constructor(
        redisConfig: RedisConfig,
        environment: AppEnvironment,
    ) : this(keyPrefix = redisConfig.keyPrefix, environment = environment)

    private val envSegment: String = environment.value

    override fun cacheKey(
        namespace: String,
        id: String,
    ): String {
        require(namespace.isNotBlank()) { "Cache namespace must not be blank." }
        require(id.isNotBlank()) { "Cache id must not be blank." }
        return "$keyPrefix:$envSegment:cache:$namespace:$id"
    }

    override fun idempotencyKey(
        userId: String,
        idempotencyKey: String,
    ): String {
        require(userId.isNotBlank()) { "userId must not be blank." }
        require(idempotencyKey.isNotBlank()) { "idempotencyKey must not be blank." }
        return "$keyPrefix:$envSegment:idem:$userId:$idempotencyKey"
    }

    override fun rateLimitKey(
        bucket: String,
        subject: String,
    ): String {
        require(bucket.isNotBlank()) { "RateLimit bucket must not be blank." }
        require(subject.isNotBlank()) { "RateLimit subject must not be blank." }
        return "$keyPrefix:$envSegment:rl:$bucket:$subject"
    }

    override fun roomEventsChannel(roomId: String): String {
        require(roomId.isNotBlank()) { "roomId must not be blank." }
        return "$keyPrefix:$envSegment:room:$roomId:events"
    }

    override fun flagSnapshotKey(
        platform: String,
        environment: String,
    ): String {
        val normalizedPlatform = platform.trim().lowercase()
        val normalizedEnv = environment.trim().lowercase()
        require(normalizedPlatform.isNotBlank()) { "Flag platform must not be blank." }
        require(normalizedEnv.isNotBlank()) { "Flag environment must not be blank." }
        return "$keyPrefix:$envSegment:flags:snapshot:$normalizedPlatform:$normalizedEnv"
    }
}
