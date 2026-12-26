package com.miscompras.backend.di

import com.miscompras.backend.config.DefaultEnvConfigLoader
import com.miscompras.backend.config.DefaultFeatureFlagProvider
import com.miscompras.backend.config.DefaultHierarchicalConfigSource
import com.miscompras.backend.contracts.common.ClockProvider
import com.miscompras.backend.contracts.common.IdGenerator
import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.backend.contracts.config.ConfigSource
import com.miscompras.backend.contracts.config.EnvConfigLoader
import com.miscompras.backend.contracts.config.FeatureFlagProvider
import com.miscompras.backend.contracts.validation.StandardZeroKnowledgeGuard
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.backend.flags.DefaultEnvEnvironmentKeyMapper
import com.miscompras.backend.flags.EnvBootstrapFlagProviderLink
import com.miscompras.backend.flags.EnvEnvironmentKeyMapper
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import com.miscompras.core.contracts.flags.FeatureFlagEvaluator
import com.miscompras.core.contracts.flags.FlagProviderLink
import org.koin.dsl.module

fun configModule(appConfig: AppConfig? = null) =
    module {
        single<ConfigSource> { DefaultHierarchicalConfigSource() }
        single<EnvConfigLoader> { DefaultEnvConfigLoader(get<ConfigSource>()) }
        single<AppConfig> { appConfig ?: get<EnvConfigLoader>().load() }
        single<EnvEnvironmentKeyMapper> { DefaultEnvEnvironmentKeyMapper.fromConfigSource(get<ConfigSource>()) }
        single<FlagProviderLink> {
            EnvBootstrapFlagProviderLink(
                appConfig = get<AppConfig>(),
                configSource = get<ConfigSource>(),
                environmentKeyMapper = get<EnvEnvironmentKeyMapper>(),
            )
        }
        @Suppress("DEPRECATION")
        single<FeatureFlagProvider> {
            DefaultFeatureFlagProvider(
                evaluator = get<FeatureFlagEvaluator>(),
                environment = get<EnvEnvironmentKeyMapper>().toFlagEnvironment(get<AppConfig>().environment),
            )
        }
        single<ClockProvider> { DefaultClockProvider() }
        single<IdGenerator> { DefaultIdGenerator() }
        single<ZeroKnowledgeGuard> { StandardZeroKnowledgeGuard(get(), get()) }
    }
