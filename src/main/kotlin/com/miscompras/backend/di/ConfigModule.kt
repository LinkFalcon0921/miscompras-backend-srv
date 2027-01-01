package com.miscompras.backend.di

import com.miscompras.backend.application.services.DefaultZeroKnowledgeGuard
import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.config.RauthyConfigSectionLoader
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.EnvConfigLoader
import com.miscompras.backend.contracts.config.FlagKeyMapper
import com.miscompras.backend.contracts.config.FlagProviderKind
import com.miscompras.backend.contracts.config.FlagResilienceCache
import com.miscompras.backend.contracts.config.RauthyOidcConfig
import com.miscompras.backend.contracts.config.StickyFallbackPolicy
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.backend.flags.DefaultEnvBootstrapFlagProviderLink
import com.miscompras.backend.flags.DefaultFlagKeyMapper
import com.miscompras.backend.flags.DefaultFlagRevisionHasher
import com.miscompras.backend.flags.DefaultFlagSafetyPolicy
import com.miscompras.backend.flags.DefaultPlatformRoutingFlagProviderLink
import com.miscompras.backend.flags.DefaultResilientFlagProviderChain
import com.miscompras.backend.flags.DefaultStickyFallbackPolicy
import com.miscompras.backend.flags.FlagQualifiers
import com.miscompras.backend.flags.FlagRevisionHasher
import com.miscompras.backend.flags.FlagSafetyPolicy
import com.miscompras.backend.flags.cache.DefaultFlagResilienceCache
import com.miscompras.backend.flags.remote.DefaultGrowthBookStubFlagProviderLink
import com.miscompras.backend.flags.remote.DefaultUnleashFlagProviderLink
import com.miscompras.backend.flags.security.BackendBootstrapSecretVerifier
import com.miscompras.backend.flags.security.DefaultBackendBootstrapSecretVerifier
import com.miscompras.backend.flags.unleash.DefaultUnleashSdkClient
import com.miscompras.backend.flags.unleash.UnleashSdkClient
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.core.contracts.flags.FlagEnvironmentKeyMapper
import com.miscompras.core.contracts.flags.FlagProviderLink
import com.miscompras.core.contracts.flags.FlagValueParser
import com.miscompras.core.contracts.flags.ScopedFlagManager
import com.miscompras.core.models.FlagPlatform
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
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
        single<ClockProvider> { DefaultClockProvider() }
        single<IdGenerator> { DefaultIdGenerator() }
        single<FlagSafetyPolicy> { DefaultFlagSafetyPolicy() }
        single<FlagRevisionHasher> { DefaultFlagRevisionHasher() }
        single<FlagKeyMapper> { DefaultFlagKeyMapper() }
        single<StickyFallbackPolicy> {
            val runtime = get<AppConfig>().featureFlagRuntime
            DefaultStickyFallbackPolicy(
                searchErrorDelayMs = runtime.searchErrorDelayMs,
                notFoundDelayMs = runtime.notFoundDelayMs,
            )
        }
        single<FlagResilienceCache> {
            val runtime = get<AppConfig>().featureFlagRuntime
            DefaultFlagResilienceCache(
                ttlMs = runtime.resilienceCacheTtlSeconds * 1_000L,
                maxEntries = runtime.resilienceCacheMaxEntries,
                preExpiryRevalidateMs = runtime.cachePreExpiryRevalidateMs,
            )
        }
        single<FlagProviderLink>(named(FlagQualifiers.ENV_BOOTSTRAP_PROVIDER)) {
            DefaultEnvBootstrapFlagProviderLink(
                appConfig = get<AppConfig>(),
                configSource = get<ConfigSource>(),
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                flagValueParser = get<FlagValueParser>(),
                flagSafetyPolicy = get<FlagSafetyPolicy>(),
                revisionHasher = get<FlagRevisionHasher>(),
                flagKeyMapper = get<FlagKeyMapper>(),
            )
        }
        single<UnleashSdkClient>(named(FlagQualifiers.CLIENT_UNLEASH_SDK_CLIENT)) {
            val runtime = get<AppConfig>().featureFlagRuntime
            check(runtime.isClientUnleashActive) {
                "Client UnleashSdkClient is unavailable when CLIENT_UNLEASH_ENABLED=false and 'unleash' is not in FLAG_PROVIDERS."
            }
            getOrNull<UnleashSdkClient>()
                ?: DefaultUnleashSdkClient(
                    config = runtime.clientUnleash,
                    flagValueParser = get<FlagValueParser>(),
                    flagSafetyPolicy = get<FlagSafetyPolicy>(),
                )
        }
        single<UnleashSdkClient>(named(FlagQualifiers.SERVER_UNLEASH_SDK_CLIENT)) {
            val runtime = get<AppConfig>().featureFlagRuntime
            check(runtime.isServerUnleashActive) {
                "Server UnleashSdkClient is unavailable when SERVER_UNLEASH_ENABLED=false and 'unleash' is not in SERVER_FLAG_PROVIDERS."
            }
            getOrNull<UnleashSdkClient>()
                ?: DefaultUnleashSdkClient(
                    config = runtime.serverUnleash,
                    flagValueParser = get<FlagValueParser>(),
                    flagSafetyPolicy = get<FlagSafetyPolicy>(),
                )
        }
        single<FlagProviderLink>(named(FlagQualifiers.CLIENT_REMOTE_FLAG_PROVIDER)) {
            DefaultUnleashFlagProviderLink(
                unleashClient = get<UnleashSdkClient>(named(FlagQualifiers.CLIENT_UNLEASH_SDK_CLIENT)),
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                flagSafetyPolicy = get<FlagSafetyPolicy>(),
                revisionHasher = get<FlagRevisionHasher>(),
                flagKeyMapper = get<FlagKeyMapper>(),
            )
        }
        single<FlagProviderLink>(named(FlagQualifiers.SERVER_REMOTE_FLAG_PROVIDER)) {
            DefaultUnleashFlagProviderLink(
                unleashClient = get<UnleashSdkClient>(named(FlagQualifiers.SERVER_UNLEASH_SDK_CLIENT)),
                environmentKeyMapper = get<FlagEnvironmentKeyMapper>(),
                flagSafetyPolicy = get<FlagSafetyPolicy>(),
                revisionHasher = get<FlagRevisionHasher>(),
                flagKeyMapper = get<FlagKeyMapper>(),
            )
        }
        single<FlagProviderLink>(named(FlagQualifiers.GROWTHBOOK_FLAG_PROVIDER)) {
            DefaultGrowthBookStubFlagProviderLink(
                revisionHasher = get<FlagRevisionHasher>(),
            )
        }
        single<FlagProviderLink>(named(FlagQualifiers.MOBILE_FLAG_CHAIN)) {
            buildResilientChain(
                platform = FlagPlatform.MOBILE,
                kinds = get<AppConfig>().featureFlagRuntime.clientProviders,
            )
        }
        single<FlagProviderLink>(named(FlagQualifiers.BACKEND_FLAG_CHAIN)) {
            buildResilientChain(
                platform = FlagPlatform.BACKEND,
                kinds = get<AppConfig>().featureFlagRuntime.serverProviders,
            )
        }
        single<FlagProviderLink> {
            DefaultPlatformRoutingFlagProviderLink(
                mobileChain = get<FlagProviderLink>(named(FlagQualifiers.MOBILE_FLAG_CHAIN)),
                backendChain = get<FlagProviderLink>(named(FlagQualifiers.BACKEND_FLAG_CHAIN)),
            )
        }
        single<ZeroKnowledgeGuard> {
            DefaultZeroKnowledgeGuard(
                envelopeValidator = get(),
                backendFlags = get<ScopedFlagManager>(named(FlagQualifiers.BACKEND_SCOPED_FLAGS)),
            )
        }
    }

private fun Scope.buildResilientChain(
    platform: FlagPlatform,
    kinds: List<FlagProviderKind>,
): FlagProviderLink {
    val ordered =
        kinds.map { kind ->
            val link =
                when (kind) {
                    FlagProviderKind.UNLEASH ->
                        when (platform) {
                            FlagPlatform.MOBILE -> get<FlagProviderLink>(named(FlagQualifiers.CLIENT_REMOTE_FLAG_PROVIDER))
                            FlagPlatform.BACKEND -> get<FlagProviderLink>(named(FlagQualifiers.SERVER_REMOTE_FLAG_PROVIDER))
                        }
                    FlagProviderKind.GROWTHBOOK -> get<FlagProviderLink>(named(FlagQualifiers.GROWTHBOOK_FLAG_PROVIDER))
                    FlagProviderKind.ENV -> get<FlagProviderLink>(named(FlagQualifiers.ENV_BOOTSTRAP_PROVIDER))
                }
            kind to link
        }
    return DefaultResilientFlagProviderChain(
        platform = platform,
        orderedProviders = ordered,
        keyMapper = get<FlagKeyMapper>(),
        stickyPolicy = get<StickyFallbackPolicy>(),
        resilienceCache = get<FlagResilienceCache>(),
        flagSafetyPolicy = get<FlagSafetyPolicy>(),
        clockProvider = get<ClockProvider>(),
    )
}
