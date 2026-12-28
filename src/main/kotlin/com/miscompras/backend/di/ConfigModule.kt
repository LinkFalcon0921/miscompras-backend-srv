package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultZeroKnowledgeGuard
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.config.DefaultFeatureFlagProvider
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.config.RauthyConfigSectionLoader
import com.miscompras.backend.contracts.cache.CacheKeyBuilder
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.EnvConfigLoader
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.backend.flags.DefaultEnvBootstrapFlagProviderLink
import com.miscompras.backend.flags.DefaultFlagRevisionHasher
import com.miscompras.backend.flags.DefaultFlagSafetyPolicy
import com.miscompras.backend.flags.FlagQualifiers
import com.miscompras.backend.flags.FlagRevisionHasher
import com.miscompras.backend.flags.FlagSafetyPolicy
import com.miscompras.backend.flags.cache.DefaultCachedFlagProviderLink
import com.miscompras.backend.flags.cache.FlagSnapshotCache
import com.miscompras.backend.flags.remote.DefaultUnleashFlagProviderLink
import com.miscompras.backend.flags.security.BackendBootstrapSecretVerifier
import com.miscompras.backend.flags.security.DefaultBackendBootstrapSecretVerifier
import com.miscompras.backend.flags.toFlagEnvironment
import com.miscompras.backend.flags.unleash.DefaultUnleashSdkClient
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import org.koin.core.qualifier.named
import org.koin.dsl.binds
import org.koin.dsl.module

fun configModule(appConfig: AppConfig? = null) =
    module {
        single<ConfigSource> { DefaultHierarchicalConfigSource() }
        single<EnvConfigLoader> { DefaultEnvConfigLoader(get<ConfigSource>()) }
        single<AppConfig> { appConfig ?: get<EnvConfigLoader>().load() }
        single<RauthyOidcConfig> { RauthyConfigSectionLoader.load(get<ConfigSource>()) }
        single<BackendBootstrapSecretVerifier> {
            DefaultBackendBootstrapSecretVerifier(get<AppConfig>().effectiveBackendBootstrapSecrets)
        }
        single<FlagSafetyPolicy> { DefaultFlagSafetyPolicy() }
        single<FlagRevisionHasher> { DefaultFlagRevisionHasher() }
        single<FlagProviderLink>(named(FlagQualifiers.ENV_BOOTSTRAP_PROVIDER)) {
            DefaultEnvBootstrapFlagProviderLink(
                appConfig = get<AppConfig>(),
                configSource = get<ConfigSource>(),
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                flagValueParser = get<FlagValueParser>(),
                flagSafetyPolicy = get<FlagSafetyPolicy>(),
                revisionHasher = get<FlagRevisionHasher>(),
            )
        }
        single<UnleashSdkClient> {
            val runtime = get<AppConfig>().featureFlagRuntime
            check(runtime.isUnleashActive) {
                "UnleashSdkClient is unavailable when Unleash is disabled (UNLEASH_ENABLED=false, FLAGS_PROVIDER_MODE=env)."
            }
            DefaultUnleashSdkClient(
                config = runtime.unleash,
                flagValueParser = get<FlagValueParser>(),
                flagSafetyPolicy = get<FlagSafetyPolicy>(),
            )
        }
        single<FlagProviderLink>(named(FlagQualifiers.CACHED_FLAG_PROVIDER)) {
            DefaultCachedFlagProviderLink(
                cacheStore = get<CacheStore>(),
                cacheKeyBuilder = get<CacheKeyBuilder>(),
                clockProvider = get<ClockProvider>(),
                ttlSeconds = get<AppConfig>().featureFlagRuntime.cacheTtlSeconds,
            )
        } binds arrayOf(FlagSnapshotCache::class)
        single<FlagProviderLink>(named(FlagQualifiers.REMOTE_FLAG_PROVIDER)) {
            val runtime = get<AppConfig>().featureFlagRuntime
            val snapshotCache =
                if (runtime.cacheEnabled) {
                    get<FlagSnapshotCache>(named(FlagQualifiers.CACHED_FLAG_PROVIDER))
                } else {
                    null
                }
            DefaultUnleashFlagProviderLink(
                unleashClient = get<UnleashSdkClient>(),
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                flagSafetyPolicy = get<FlagSafetyPolicy>(),
                revisionHasher = get<FlagRevisionHasher>(),
                onSnapshotFetched =
                    if (snapshotCache != null) {
                        { ctx, snap -> snapshotCache.store(ctx, snap) }
                    } else {
                        null
                    },
            )
        }
        single<FlagProviderLink> {
            val runtime = get<AppConfig>().featureFlagRuntime
            val envFallback = get<FlagProviderLink>(named(FlagQualifiers.ENV_BOOTSTRAP_PROVIDER))
            if (!runtime.isUnleashActive) {
                envFallback
            } else if (runtime.cacheEnabled) {
                val remoteLink = get<FlagProviderLink>(named(FlagQualifiers.REMOTE_FLAG_PROVIDER))
                val cacheLink = get<FlagProviderLink>(named(FlagQualifiers.CACHED_FLAG_PROVIDER))
                FlagProviderLink.link(remoteLink, cacheLink, envFallback)
            } else {
                val remoteLink = get<FlagProviderLink>(named(FlagQualifiers.REMOTE_FLAG_PROVIDER))
                FlagProviderLink.link(remoteLink, envFallback)
            }
        }
        @Suppress("DEPRECATION")
        single<FeatureFlagProvider> {
            DefaultFeatureFlagProvider(
                evaluator = get<FeatureFlagEvaluator>(),
                environment = get<FlagEnvironmentKeyMapper>().toFlagEnvironment(get<AppConfig>().environment),
            )
        }
        single<ClockProvider> { DefaultClockProvider() }
        single<IdGenerator> { DefaultIdGenerator() }
        single<ZeroKnowledgeGuard> { DefaultZeroKnowledgeGuard(get(), get()) }
    }
