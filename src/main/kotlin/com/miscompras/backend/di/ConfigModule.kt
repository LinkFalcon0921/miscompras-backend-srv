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
import com.miscompras.backend.contracts.validation.LifecyclePolicyValidator
import com.miscompras.backend.contracts.validation.StandardLifecyclePolicyValidator
import com.miscompras.backend.contracts.validation.StandardZeroKnowledgeGuard
import com.miscompras.backend.contracts.validation.ZeroKnowledgeGuard
import com.miscompras.backend.infrastructure.common.DefaultClockProvider
import com.miscompras.backend.infrastructure.common.DefaultIdGenerator
import org.koin.dsl.module

fun configModule(appConfig: AppConfig? = null) =
    module {
        single<ConfigSource> { DefaultHierarchicalConfigSource() }
        single<EnvConfigLoader> { DefaultEnvConfigLoader(get<ConfigSource>()) }
        single<AppConfig> { appConfig ?: get<EnvConfigLoader>().load() }
        single<FeatureFlagProvider> { DefaultFeatureFlagProvider(get<AppConfig>().featureFlags) }
        single<ClockProvider> { DefaultClockProvider() }
        single<IdGenerator> { DefaultIdGenerator() }
        single<ZeroKnowledgeGuard> { StandardZeroKnowledgeGuard(get(), get()) }
        single<LifecyclePolicyValidator> { StandardLifecyclePolicyValidator(get()) }
    }
