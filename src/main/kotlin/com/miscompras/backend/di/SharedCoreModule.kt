package com.miscompras.backend.di

import org.koin.dsl.module

/**
 * Composition Root module exclusively responsible for binding `:shared-domain`
 * `Default*` implementations against `:shared-contracts` interfaces.
 *
 * Per GEMINI.md, no other package in this repository may import `:shared-domain`.
 * Concrete bindings will be registered here in Phase 0.2 once exact shared-core
 * symbols are finalized.
 */
val sharedCoreModule =
    module {
        // Phase 0.2: Bind com.miscompras.core.domain.Default* -> com.miscompras.core.contracts.*
    }
