package com.miscompras.backend.di

import com.miscompras.backend.contracts.config.AppConfig
import com.miscompras.core.contracts.domain.AccessPolicy
import com.miscompras.core.contracts.domain.CacheEvictionPolicy
import com.miscompras.core.contracts.domain.CardStateMachine
import com.miscompras.core.contracts.domain.CardValidator
import com.miscompras.core.contracts.domain.ConflictResolver
import com.miscompras.core.contracts.domain.EnvelopeValidator
import com.miscompras.core.contracts.domain.GalleryClassifier
import com.miscompras.core.contracts.domain.InvitePolicy
import com.miscompras.core.contracts.domain.LifecyclePolicyValidator
import com.miscompras.core.contracts.domain.ModerationPolicy
import com.miscompras.core.contracts.domain.OfflineReconciler
import com.miscompras.core.contracts.domain.RoomMetricsCalculator
import com.miscompras.core.contracts.domain.RoomStateMachine
import com.miscompras.core.contracts.domain.SettlementCalculator
import com.miscompras.core.contracts.domain.TextSanitizer
import com.miscompras.core.domain.DefaultAccessPolicy
import com.miscompras.core.domain.DefaultCacheEvictionPolicy
import com.miscompras.core.domain.DefaultCardStateMachine
import com.miscompras.core.domain.DefaultCardValidator
import com.miscompras.core.domain.DefaultConflictResolver
import com.miscompras.core.domain.DefaultEnvelopeValidator
import com.miscompras.core.domain.DefaultGalleryClassifier
import com.miscompras.core.domain.DefaultInvitePolicy
import com.miscompras.core.domain.DefaultLifecyclePolicyValidator
import com.miscompras.core.domain.DefaultModerationPolicy
import com.miscompras.core.domain.DefaultOfflineReconciler
import com.miscompras.core.domain.DefaultRoomMetricsCalculator
import com.miscompras.core.domain.DefaultRoomStateMachine
import com.miscompras.core.domain.DefaultSettlementCalculator
import com.miscompras.core.domain.DefaultTextSanitizer
import org.koin.dsl.module

/**
 * Composition Root module exclusively responsible for binding `:shared-domain`
 * `Default*` implementations against `:shared-contracts` interfaces.
 *
 * Per GEMINI.md, no other package in this repository may import `:shared-domain`.
 */
val sharedCoreModule =
    module {
        single<TextSanitizer> { DefaultTextSanitizer() }
        single<AccessPolicy> { DefaultAccessPolicy() }
        single<CacheEvictionPolicy> { DefaultCacheEvictionPolicy() }
        single<CardStateMachine> { DefaultCardStateMachine() }
        single<CardValidator> { DefaultCardValidator() }
        single<ConflictResolver> { DefaultConflictResolver() }
        single<EnvelopeValidator> { DefaultEnvelopeValidator(get<AppConfig>().envelopePolicy) }
        single<GalleryClassifier> { DefaultGalleryClassifier() }
        single<InvitePolicy> { DefaultInvitePolicy() }
        single<LifecyclePolicyValidator> { DefaultLifecyclePolicyValidator() }
        single<ModerationPolicy> { DefaultModerationPolicy(get()) }
        single<OfflineReconciler> { DefaultOfflineReconciler(get(), get()) }
        single<RoomMetricsCalculator> { DefaultRoomMetricsCalculator() }
        single<RoomStateMachine> { DefaultRoomStateMachine() }
        single<SettlementCalculator> { DefaultSettlementCalculator() }
    }
