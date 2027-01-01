# Feature Flag & Server Configuration Provider Refactor

* **Author:** Elio Ramos
* **Date:** 2026-12-31

## Overview

This refactor restructures how `miscompras-backend-srv` resolves feature flags and server configuration values across remote providers (`unleash`, extensible `growthbook` slot) and local environment configuration (`env`). It retains the existing `FlagPlatform` (`MOBILE` vs. `BACKEND`) separation from `miscompras-shared-core`, routes each platform through its own `.env`-configured provider chain (`FLAG_PROVIDERS` and `SERVER_FLAG_PROVIDERS`), splits fallback cooldowns into separate error vs. missing-key delays, removes the manually configured cache provider link and the deprecated `DefaultFeatureFlagProvider` adapter, and simplifies Koin DI wiring.

## Analysis

Across all seven Goldfish lenses (`design`, `codebase-details`, `zoom-out`, `comprehension`, `implementation-readiness`, `structural`, and `inventive-catalyst`), the review surfaced five major architectural tensions, resolved with the author's constraints as follows:

1. **Separated Cooldowns (`search_error` vs. `not_found`) & Observability:**
   * *Risk:* Using a single per-key cooldown (`30m`–`24h`) conflates transient provider network errors with missing keys, hiding newly added flags and masking outages.
   * *Resolution:* Split the delay into two configurable `.env` variables: one for provider search/transport errors (e.g., `FLAG_PROVIDER_SEARCH_ERROR_DELAY`) and one for missing/not-found keys (e.g., `FLAG_PROVIDER_NOT_FOUND_DELAY`). When a flag is missing, it defaults safely to `false` (or its defined safe default) and logs the cause (`DEBUG` / `WARN` / `INFO`) indicating which flag variables were missing or failed to arrive from the upstream provider. Sticky-key state tables must be bounded (LRU/TTL) and use single-flight coalescing on expiry.

2. **Two-Tier Caching & `FlagEvaluationContext` Resilience Fallback:**
   * *Risk:* Having each provider manage its own internal cache while also maintaining an automatic service-level response cache keyed by `FlagEvaluationContext` creates two uncoordinated lifecycles and risks unbounded memory growth if high-cardinality attributes (`userId`, `sessionId`) are included.
   * *Resolution:* Keep the service-level response cache out of the healthy hot path (write-through/async update on success; read-only as a last-resort resilience cushion when all providers and `env` fail/miss), and project cache keys onto bounded, low-cardinality dimensions (`FlagPlatform`, `flagKey`, `environment`, and allowlisted non-PII attributes) with an explicit max-entry cap and TTL. **Pre-expiry revalidation rule:** the cache must never override an upcoming provider retry window—if the remaining time until upstream provider revalidation (`search_error` / `not_found` delay) is within the pre-expiry threshold (e.g., `<= 2m`), the service must bypass/revalidate against the upstream providers first instead of serving stale fallback cache.

3. **Key Separation Without `feature.` Noise in Remote Providers:**
   * *Risk:* Collapsing `MOBILE` and `BACKEND` keys into a single `.env` namespace risks collisions, and `DefaultEnvBootstrapFlagProviderLink`, `Application.kt`, `DomainModule.kt`, and `DefaultFlagSafetyPolicy` currently use `wireKey` (`snake_case`) even for `BACKEND` flags.
   * *Resolution:* Keep remote providers (Unleash, GrowthBook) free of `feature.` or `FEATURE_` prefixes, and separate `.env` prefixes by platform so collisions are impossible:
     * **MOBILE** flags use `snake_case` in providers (e.g., `is_rauthy_login`, `login_key_prefix`) and `FEATURE_` in `.env` (e.g., `FEATURE_IS_RAUTHY_LOGIN`, `FEATURE_LOGIN_KEY_PREFIX`).
     * **BACKEND** flags use dot-separated keys in providers (e.g., `rauthy.login.enabled`, `keycloak.enabled`) and `SERVER_FEATURE_` in `.env` (e.g., `SERVER_FEATURE_RAUTHY_LOGIN_ENABLED`, `SERVER_FEATURE_KEYCLOAK_ENABLED`).
     * `BootstrapRoutes.projectLegacyFeatureFlagsConfig` continues projecting `wireKey` for legacy Mobile compatibility.

4. **Security & Zero-Knowledge Fail-Open Hazard (`DefaultZeroKnowledgeGuard`):**
   * *Risk:* Migrating `DefaultZeroKnowledgeGuard` to a multi-provider chain with fallback delays and caching introduces a fail-open risk if a stale or permissive fallback disables strict envelope validation, or if raw `FlagEvaluationContext` attributes leak to SaaS providers.
   * *Resolution:* Mark Zero-Knowledge security flags as fail-closed on provider errors and scrub/allowlist all `FlagEvaluationContext` attributes via `FlagSafetyPolicy` before they leave the backend.

5. **Bootstrap Circularity, Non-Blocking Concurrency (`no runBlocking`), & `growthbook` Stub:**
   * *Risk:* `SERVER_FLAG_PROVIDERS=unleash,env` creates a circular dependency if cold-boot settings depend on `SERVER_FLAG_PROVIDERS`. Under `GEMINI.md` §7, `runBlocking` is prohibited in `src/main` (including the existing `runBlocking` in `Application.kt` on `flagSnapshotCache.flushAndClose()`). A `growthbook` stub throwing `UnsupportedOperationException` also violates LSP (`GEMINI.md` §1.5).
   * *Resolution:* Keep tier-0 boot config strictly `.env`-only in `DefaultEnvConfigLoader` (fail-fast before Koin starts), initialize remote SDKs asynchronously on bounded dispatchers (`Dispatchers.IO.limitedParallelism(...)`), and implement the `growthbook` stub as a compliant no-op link returning `null` (with a startup `WARN` log).

### Ideal Final Result (IFR)

Healthy flag evaluations execute non-blockingly against provider-internal lock-free caches using one unified `ProviderChainFactory` parameterized by `FlagPlatform`. Only total chain + `env` failures read from a bounded resilience response cache, while tier-0 server boot remains deterministic, `.env`-only, and free of `runBlocking`.

## Goals vs. Non-Goals

* **In-Scope Goals:**
  * Separate `MOBILE` (`snake_case` in providers, `FEATURE_` in `.env`) and `BACKEND` (dot-separated `a.b.c` in providers, `SERVER_FEATURE_` in `.env`) flag keys.
  * Replace single-mode `FLAGS_PROVIDER_MODE` and manual `FLAGS_CACHE_ENABLED` link config with `.env`-configured chains (`FLAG_PROVIDERS` and `SERVER_FLAG_PROVIDERS`) plus split `search_error` and `not_found` delay variables.
  * Emit structured `INFO`/`WARN`/`DEBUG` logs when flags are missing or fail to arrive from providers, defaulting safely to `false`.
  * Remove `DefaultCachedFlagProviderLink` as a manual `.env` chain link and replace it with an automatic, bounded resilience response cache keyed by projected `FlagEvaluationContext` parameters.
  * Remove deprecated `DefaultFeatureFlagProvider` and migrate `DefaultZeroKnowledgeGuard` to `FeatureFlagEvaluator` / `ScopedFlagManager`.
  * Support `unleash`, an extensible LSP-compliant `growthbook` stub, and `env`, while simplifying Koin wiring in `ConfigModule.kt` and `SharedCoreModule.kt`.
* **Out-of-Scope Non-Goals:**
  * Modifying `miscompras-shared-core` contracts or publishing a new `com.miscompras.core` release.
  * Implementing the full GrowthBook SDK or HTTP client in this iteration.
  * Moving cold-boot secrets or infrastructure connection strings (`DATABASE_URL`, `JWT_SECRET`, `UNLEASH_API_TOKEN`) into remote flag providers.

## Alternatives Weighed

* **Single `FLAG_PROVIDERS` chain for both platforms (Zoom-Out YAGNI):** Rejected by author; keeping two `.env`-configured chains (`FLAG_PROVIDERS` and `SERVER_FLAG_PROVIDERS`) while sharing a single parameterized chain factory in Koin avoids inconsistency in Unleash where flags are already separated by `snake_case` vs. dot-separated naming.
* **Single `FLAG_PROVIDER_SEARCH_DELAY` for both errors and missing keys:** Rejected after Goldfish review; split into separate `search_error` and `not_found` delay variables to avoid masking outages or newly created flags.
* **New `Providers` interface hierarchy in `miscompras-shared-core`:** Rejected by author to avoid cross-repo churn when `FlagPlatform` enum already separates client vs. server scopes.

## Key Decisions & Staging for Next Steps

* **Core vs. Backend Boundary:** `FlagPlatform`, `FlagProviderLink`, `FeatureFlagEvaluator`, and `ScopedFlagManager` stay in `miscompras-shared-core`; dual-chain routing, split `search_error`/`not_found` cooldown policy, `FlagKeyMapper`, and resilience response caching live in `backend/:contracts` (`interface`) and `src/main` (`Default*`).
* **Ready for `egm-draft`:**
  * Exact `.env` variable names for `FLAG_PROVIDERS`, `SERVER_FLAG_PROVIDERS`, `FLAG_PROVIDER_SEARCH_ERROR_DELAY`, `FLAG_PROVIDER_NOT_FOUND_DELAY`, `FEATURE_`, and `SERVER_FEATURE_` mapping rules.
  * Bounded LRU/TTL specification for the `FlagEvaluationContext` resilience cache (with `<= 2m` pre-expiry revalidation rule) and fail-closed classification for `DefaultZeroKnowledgeGuard`.
