package com.miscompras.backend.config

import com.miscompras.backend.contracts.config.RedisConfig

internal object RedisConfigSectionLoader {
    fun load(ctx: ConfigParsingContext): RedisConfig {
        val cacheEngineDefault =
            (ctx.get("cache.engine", "CACHE_ENGINE")?.trim()?.lowercase()) == "redis"
        val redisEnabled =
            ctx.parseStrictBoolean(
                propertyKey = "redis.enabled",
                envKey = "REDIS_ENABLED",
                default = cacheEngineDefault,
            )

        val redisUri =
            ctx.get("redis.uri", "REDIS_URI")?.trim()
                ?: ctx.get("cache.redis.url", "REDIS_URL")?.trim()
                ?: ""

        if (redisEnabled && redisUri.isEmpty()) {
            ctx.errors +=
                "Missing required configuration property 'redis.uri' or environment variable 'REDIS_URI' when REDIS_ENABLED=true."
        } else if (redisEnabled && !redisUri.startsWith("redis://") && !redisUri.startsWith("rediss://")) {
            ctx.errors += "Invalid REDIS_URI. Must start with 'redis://' or 'rediss://'."
        }

        val redisConnectTimeoutMs =
            ctx.parseLong(
                "redis.connectTimeoutMs",
                "REDIS_CONNECT_TIMEOUT_MS",
                default = RedisConfig.DEFAULT_CONNECT_TIMEOUT_MS,
            )
        val redisCommandTimeoutMs =
            ctx.parseLong(
                "redis.commandTimeoutMs",
                "REDIS_COMMAND_TIMEOUT_MS",
                default = RedisConfig.DEFAULT_COMMAND_TIMEOUT_MS,
            )
        val redisKeyPrefix =
            (ctx.get("redis.keyPrefix", "REDIS_KEY_PREFIX")?.trim())
                ?.takeIf { it.isNotEmpty() }
                ?: RedisConfig.DEFAULT_KEY_PREFIX
        if (redisKeyPrefix.contains(':')) {
            ctx.errors += "Invalid REDIS_KEY_PREFIX='$redisKeyPrefix'. Must not contain ':'."
        }
        val idempotencyInProgressTtlSeconds =
            ctx.parseLong(
                "redis.idempotencyInProgressTtlSeconds",
                "REDIS_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS",
                default = RedisConfig.DEFAULT_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS,
            )
        val idempotencyCompletedTtlSeconds =
            ctx.parseLong(
                "redis.idempotencyCompletedTtlSeconds",
                "REDIS_IDEMPOTENCY_COMPLETED_TTL_SECONDS",
                default = RedisConfig.DEFAULT_IDEMPOTENCY_COMPLETED_TTL_SECONDS,
            )
        val inMemoryMaxEntries =
            ctx.parseInt(
                "cache.inMemory.maxEntries",
                "CACHE_IN_MEMORY_MAX_ENTRIES",
                default = 10_000,
                min = 1,
            )

        val validRedisUri =
            !redisEnabled ||
                (redisUri.isNotEmpty() && (redisUri.startsWith("redis://") || redisUri.startsWith("rediss://")))

        return if (validRedisUri && !redisKeyPrefix.contains(':')) {
            RedisConfig(
                enabled = redisEnabled,
                uri = redisUri,
                connectTimeoutMs = redisConnectTimeoutMs,
                commandTimeoutMs = redisCommandTimeoutMs,
                keyPrefix = redisKeyPrefix,
                idempotencyInProgressTtlSeconds = idempotencyInProgressTtlSeconds,
                idempotencyCompletedTtlSeconds = idempotencyCompletedTtlSeconds,
                inMemoryMaxEntries = inMemoryMaxEntries,
            )
        } else {
            RedisConfig(enabled = false)
        }
    }
}
