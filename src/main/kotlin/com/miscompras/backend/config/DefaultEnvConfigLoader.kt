package com.miscompras.backend.config

import com.miscompras.backend.contracts.common.VersionInfo
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.AppEnvironment
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.ConfigValidationException
import com.miscompras.backend.contracts.config.EnvConfigLoader
import com.miscompras.backend.contracts.config.ServerConfig

/**
 * Fail-fast hierarchical configuration loader orchestrating cohesive section loaders
 * (`.properties` -> `.env`/OS env -> defaults).
 *
 * Never includes secret values in [ConfigValidationException] messages.
 */
class DefaultEnvConfigLoader(
    private val configSource: ConfigSource,
) : EnvConfigLoader {
    constructor(envProvider: (String) -> String?) : this(
        configSource =
            DefaultHierarchicalConfigSource(
                propertiesMap = emptyMap(),
                envProvider = envProvider,
                allEnvProvider = { emptyMap() },
            ),
    )

    override fun load(): AppConfig {
        val ctx = ConfigParsingContext(source = configSource)

        val appEnvRaw = ctx.requireNonBlank("app.env", "APP_ENV")
        val environment =
            if (appEnvRaw.isNotEmpty()) {
                runCatching { AppEnvironment.fromString(appEnvRaw) }
                    .onFailure { ctx.errors += it.message ?: "Invalid APP_ENV" }
                    .getOrNull()
            } else {
                null
            }

        val host = ctx.get("server.host", "HOST")?.trim()?.takeIf { it.isNotEmpty() } ?: "0.0.0.0"
        val port = ctx.parseInt("server.port", "PORT", default = 8080, min = 1, max = 65535)
        val logLevel = (ctx.get("logging.level", "LOG_LEVEL") ?: "INFO").trim().uppercase()
        if (logLevel !in VALID_LOG_LEVELS) {
            ctx.errors += "Invalid LOG_LEVEL='$logLevel'. Expected one of $VALID_LOG_LEVELS."
        }

        val databaseConfig = DatabaseConfigSectionLoader.load(ctx)
        val dbAccessMode = DatabaseConfigSectionLoader.loadAccessMode(ctx)
        val redisConfig = RedisConfigSectionLoader.load(ctx)
        val securitySection = SecurityConfigSectionLoader.load(ctx, environment)
        val runtimeSection = RuntimePolicySectionLoader.load(ctx)

        val serviceVersion =
            ctx.get("app.version", "APP_VERSION") ?: VersionInfo.DEFAULT_SERVICE_VERSION
        val coreVersion =
            ctx.get("core.version", "CORE_VERSION") ?: VersionInfo.DEFAULT_CORE_VERSION
        val commitSha =
            ctx.get("app.commitSha", "GIT_COMMIT_SHA")?.takeIf { it.isNotBlank() }

        val versionInfo =
            VersionInfoFactory.create(
                serviceVersion = serviceVersion,
                coreVersion = coreVersion,
                environment = environment,
                commitSha = commitSha,
                errors = ctx.errors,
            )

        if (ctx.errors.isNotEmpty()) {
            throw ConfigValidationException(ctx.errors)
        }

        val resolvedEnv = checkNotNull(environment)
        return AppConfig(
            environment = resolvedEnv,
            server = ServerConfig(host = host, port = port, logLevel = logLevel),
            port = port,
            logLevel = logLevel,
            database = checkNotNull(databaseConfig),
            dbAccessMode = dbAccessMode,
            redis = redisConfig,
            jwt = checkNotNull(securitySection.jwt),
            authProvider = checkNotNull(securitySection.authProvider),
            cors = checkNotNull(securitySection.cors),
            rateLimit = securitySection.rateLimit,
            anonymousAuth = checkNotNull(securitySection.anonymousAuth),
            envelopePolicy = runtimeSection.envelopePolicy,
            pagination = runtimeSection.pagination,
            sse = runtimeSection.sse,
            featureFlags = runtimeSection.featureFlags,
            backendBootstrapSecret = runtimeSection.backendBootstrapSecret,
            featureFlagRuntime = runtimeSection.featureFlagRuntime,
            versionInfo = checkNotNull(versionInfo),
        )
    }

    private companion object {
        val VALID_LOG_LEVELS = setOf("TRACE", "DEBUG", "INFO", "WARN", "ERROR")
    }
}
