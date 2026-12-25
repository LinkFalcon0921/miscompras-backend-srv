package com.miscompras.backend.application.services

import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.RedisConfig

/**
 * Deterministic key builder isolating Valkey/InMemory namespaces per environment and actor.
 */
class CacheKeyBuilder(
    private val keyPrefix: String,
    private val environment: AppEnvironment,
) {
    constructor(
        redisConfig: RedisConfig,
        environment: AppEnvironment,
    ) : this(keyPrefix = redisConfig.keyPrefix, environment = environment)

    private val envSegment: String = environment.value

    fun cacheKey(
        namespace: String,
        id: String,
    ): String {
        require(namespace.isNotBlank()) { "Cache namespace must not be blank." }
        require(id.isNotBlank()) { "Cache id must not be blank." }
        return "$keyPrefix:$envSegment:cache:$namespace:$id"
    }

    fun idempotencyKey(
        userId: String,
        idempotencyKey: String,
    ): String {
        require(userId.isNotBlank()) { "userId must not be blank." }
        require(idempotencyKey.isNotBlank()) { "idempotencyKey must not be blank." }
        return "$keyPrefix:$envSegment:idem:$userId:$idempotencyKey"
    }

    fun rateLimitKey(
        bucket: String,
        subject: String,
    ): String {
        require(bucket.isNotBlank()) { "RateLimit bucket must not be blank." }
        require(subject.isNotBlank()) { "RateLimit subject must not be blank." }
        return "$keyPrefix:$envSegment:rl:$bucket:$subject"
    }

    fun roomEventsChannel(roomId: String): String {
        require(roomId.isNotBlank()) { "roomId must not be blank." }
        return "$keyPrefix:$envSegment:room:$roomId:events"
    }
}
