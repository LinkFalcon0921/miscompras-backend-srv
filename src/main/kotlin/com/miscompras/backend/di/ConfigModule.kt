package com.miscompras.backend.di

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.config.DefaultFeatureFlagProvider
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.contracts.cache.CacheStore
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.EnvConfigLoader
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.contracts.validation.StandardZeroKnowledgeGuard
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.backend.flags.EnvBootstrapFlagProviderLink
import com.miscompras.backend.flags.cache.CachedFlagProviderLink
import com.miscompras.backend.flags.remote.UnleashFlagProviderLink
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
import org.koin.dsl.module

fun configModule(appConfig: AppConfig? = null) =
    module {
        single<ConfigSource> { DefaultHierarchicalConfigSource() }
        single<EnvConfigLoader> { DefaultEnvConfigLoader(get<ConfigSource>()) }
        single<AppConfig> { appConfig ?: get<EnvConfigLoader>().load() }
        single<BackendBootstrapSecretVerifier> {
            DefaultBackendBootstrapSecretVerifier(get<AppConfig>().effectiveBackendBootstrapSecrets)
        }
        single<EnvBootstrapFlagProviderLink> {
            EnvBootstrapFlagProviderLink(
                appConfig = get<AppConfig>(),
                configSource = get<ConfigSource>(),
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                flagValueParser = get<FlagValueParser>(),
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
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
            )
        }
        single<CachedFlagProviderLink> {
            CachedFlagProviderLink(
                cacheStore = get<CacheStore>(),
                ttlSeconds = get<AppConfig>().featureFlagRuntime.cacheTtlSeconds,
            )
        }
        single<FlagProviderLink> {
            val runtime = get<AppConfig>().featureFlagRuntime
            val envFallback = get<EnvBootstrapFlagProviderLink>()
            if (!runtime.isUnleashActive) {
                envFallback
            } else if (runtime.cacheEnabled) {
                val cacheLink = get<CachedFlagProviderLink>()
                val remoteLink =
                    UnleashFlagProviderLink(
                        unleashClient = get<UnleashSdkClient>(),
                        environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                        onSnapshotFetched = { ctx, snap -> cacheLink.store(ctx, snap) },
                    )
                FlagProviderLink.link(remoteLink, cacheLink, envFallback)
            } else {
                val remoteLink =
                    UnleashFlagProviderLink(
                        unleashClient = get<UnleashSdkClient>(),
                        environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                    )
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
        single<ZeroKnowledgeGuard> { StandardZeroKnowledgeGuard(get(), get()) }
    }
