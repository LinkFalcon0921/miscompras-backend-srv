# Changelog

Todos los cambios notables de `miscompras-backend-srv` se documentan en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y el versionado cumple la regla estricta `MAJOR.MINOR.HOTFIX` definida en `GEMINI.md` y sincronizada con `gradle.properties`.

## [Unreleased]

## [0.8.9] - 2027-01-02

### Added
- **`/health/ready` descriptivo (`HealthRoutes.kt`):** campo aditivo `components` (`List<ReadinessComponentDetail>`) con nombre real del componente (`valkey-cache` vs `in-memory-cache`, nombre del componente de BD), `status`, `latencyMs` y `reason` sanitizado (sin URIs, credenciales ni stack traces), preservando `status`, `dependencies.database` y `dependencies.cache`.
- **Caché de `/health/ready` gestionado por flags (`DefaultCachingHealthCheckPort.kt`):** caché en memoria lock-free (`AtomicReference`) con TTL por defecto de **1 hora (`3_600_000` ms)**, gobernado dinámicamente vía Unleash / `.env`:
  - `FeatureFlagKeys.HEALTH_READINESS_CACHE_ENABLED` (`health.readiness.cache.enabled` / `SERVER_FEATURE_HEALTH_READINESS_CACHE_ENABLED`, default `true`).
  - TTL dinámico vía `health.readiness.cache.ttl.ms` / `HEALTH_READINESS_CACHE_TTL_MS` (default `3600000`).
  - Nunca cachea reportes `DEGRADED`/`UNHEALTHY` para que la recuperación se refleje de inmediato.
- **Trazas seguras de diagnóstico en `staging`:**
  - `StatusPages.logHttpError` ahora registra `errorType`, `origin` (primer frame en `com.miscompras.backend.*`) y `message` sanitizado en todas las severidades (`DEBUG`/`INFO`/`WARN`/`ERROR`), adjuntando `cause`/stack trace únicamente en `ERROR` (`5xx`).
  - Logs `INFO`/`WARN` por fase en `DefaultRauthyOidcAuthService` y `DefaultValkeyOidcStateStore` (con `keyFingerprint` de 8 hex de SHA-256 y distinción entre entrada vacía, miss en caché y error de deserialización JSON), sin exponer secretos, tokens, cookies ni valores en claro.
- **Pruebas:** nuevos tests en `DefaultCachingHealthCheckPortSpec.kt` y aserciones ampliadas en `BootstrapAndHealthRoutesSpec.kt`.

### Changed
- Restaurada sintaxis compatible con `ktlint` en `RedisModule.kt` (`val redisConfig = get<AppConfig>().redis`).
- Versión del servicio actualizada a `0.8.9` (`gradle.properties`, `CHANGELOG.md` y `.env.example`).

## [0.8.8] - 2027-01-01

### Changed
- **Migración a `com.miscompras.core:0.8.1` y limpieza de bootstrap flags:**
  - Actualizado `miscompras-core` de `0.8.0` a `0.8.1` en `gradle/libs.versions.toml`.
  - Eliminada la proyección legacy `feature_flags.flags_map` y `feature_flags.key_rotation_on_ephemeral_expiry` en `BootstrapRoutes.kt` (`GET /v1/bootstrap/config`), dejando `flag_snapshot` como única fuente de verdad de booleanos y preservando `feature_flags.allowed_invite_durations`.
  - Migradas las aserciones de `BootstrapAndHealthRoutesSpec.kt` y `EnvBootstrapFlagsSpec.kt` de `featureFlags.flagsMap` a `flagSnapshot`.
- **Alineación de `RauthyConfigSectionLoader` y `DefaultRauthyOidcAuthService` con `ProviderLink`:**
  - Evaluado el estado habilitado de Rauthy usando la clave canónica `FeatureFlagKeys.AUTH_RAUTHY_OIDC_ENABLED` (`auth.rauthy.enabled` / `SERVER_FEATURE_AUTH_RAUTHY_ENABLED`), asegurando `config.enabled = true` cuando `AUTH_PROVIDER=rauthy_jwks` y `RAUTHY_*` están presentes.
  - Agregado log `WARN` diagnóstico en `DefaultRauthyOidcAuthService.ensureEnabled()` (`flagEnabled=..., configEnabled=...`) sin exponer secretos.
- Versión del servicio actualizada a `0.8.8` (`gradle.properties`, `CHANGELOG.md` y `.env.example`).

## [0.8.7] - 2027-01-01

### Changed
- **`VersionInfo` desacoplado de constantes hardcodeadas:** `contracts/build.gradle.kts` genera `version-info.properties` desde `gradle.properties` (`version`) y `gradle/libs.versions.toml` (`miscompras-core`), y `VersionInfo` resuelve sus valores dinámicamente desde `.env` (`APP_VERSION`, `CORE_VERSION`, `GIT_COMMIT_SHA`) o el recurso generado, añadiendo `VersionInfo.resolve(...)` y `VersionInfo.forTest(...)` parametrizables para pruebas.
- Versión del servicio actualizada a `0.8.7` (`gradle.properties`, `CHANGELOG.md` y `.env.example`).

## [0.8.6] - 2027-01-01

### Changed
- **Sesión única compartida de Unleash (`UNLEASH_*`):** unificados `UnleashSdkClient` y `UnleashSdkConfig` en una sola sesión compartida entre `CLIENT_REMOTE_FLAG_PROVIDER` (`MOBILE`) y `SERVER_REMOTE_FLAG_PROVIDER` (`BACKEND`).
- **Activación gobernada exclusivamente por cadenas:** eliminados `CLIENT_UNLEASH_ENABLED` y `SERVER_UNLEASH_ENABLED`; Unleash se activa automáticamente cuando `unleash` está presente en `FLAG_PROVIDERS` o `SERVER_FLAG_PROVIDERS`.
- Versión del servicio actualizada a `0.8.6` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md` y `.env.example`).

## [0.8.5] - 2027-01-01

### Added
- **Cadenas duales de proveedores de Feature Flags (`FLAG_PROVIDERS` / `SERVER_FLAG_PROVIDERS`):** soporte configurable vía `.env` mediante `FlagProviderKind` (`unleash`, `growthbook` [stub extensible LSP-compliant en `DefaultGrowthBookStubFlagProviderLink`], `env`), enrutado por `FlagPlatform` (`MOBILE` vs `BACKEND`) en `DefaultPlatformRoutingFlagProviderLink` y `DefaultResilientFlagProviderChain`.
- **Cooldowns separados (`search_error` vs. `not_found`) y trazabilidad:** `DefaultStickyFallbackPolicy` con `FLAG_PROVIDER_SEARCH_ERROR_DELAY` (default `30s`) y `FLAG_PROVIDER_NOT_FOUND_DELAY` (default `30m`), logs estructurados (`WARN`/`INFO`/`DEBUG`) ante fallos o claves faltantes, y default seguro a `false`.
- **Caché de resiliencia acotada con revalidación previa:** `DefaultFlagResilienceCache` por proyecciones de `FlagEvaluationContext` (`FLAGS_RESILIENCE_CACHE_MAX_ENTRIES`, `FLAGS_RESILIENCE_CACHE_TTL_SECONDS`) con regla de revalidación previa (`FLAGS_CACHE_PRE_EXPIRY_REVALIDATE`, default `2m`) para evitar servir caché obsoleta cuando está por expirar el cooldown del proveedor primario.
- **Unleash independiente para Cliente y Servidor:** configuración fail-fast separada sin fallback (`CLIENT_UNLEASH_*` y `SERVER_UNLEASH_*`) con instancias independientes de `UnleashSdkClient` en Koin (`ConfigModule.kt`) y lifecycle en `Application.kt`.
- **Convención de claves por plataforma (`DefaultFlagKeyMapper`):** `MOBILE` en `snake_case` con prefijo `FEATURE_*` en `.env` y `BACKEND` con claves separadas por puntos (`rauthy.login.enabled`, etc.) con prefijo `SERVER_FEATURE_*` en `.env`, sin prefijos `feature.` en proveedores remotos.
- **Pruebas:** suite `ResilientFlagPipelineSpec` y actualización de specs de contratos, configuración, Koin y simulación dinámica.

### Changed
- Renombrado `BackendFeatureFlag` (`FeatureFlagContracts.kt`) a `FeatureFlagKeys` (`FeatureFlagKeys.kt`) y migración de `DefaultZeroKnowledgeGuard` a `ScopedFlagManager`.
- Versión del servicio actualizada a `0.8.5` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md` y `.env.example`).

### Removed
- Eliminados el adaptador deprecado `DefaultFeatureFlagProvider` / `FeatureFlagProvider`, `DefaultCachedFlagProviderLink`, `FlagSnapshotCache` y el uso de `runBlocking` en `Application.kt`.

## [0.8.4] - 2026-12-31

### Added
- **Flujo OIDC BFF con Rauthy y Valkey (`/v1/auth/rauthy/*`):** endpoints `GET /v1/auth/rauthy/login` (PKCE `S256` + `state`/`nonce`), `GET /v1/auth/rauthy/register` (redirección `302` al registro hospedado de Rauthy con `OPEN_USER_REG=true` sin exponer credenciales al BFF), `GET /v1/auth/rauthy/callback` (consumo atómico `GETDEL` en Valkey, intercambio interno Docker y redirección `302` con `handoff_code` efímero sin tokens en URL), `POST /v1/auth/rauthy/exchange`, `POST /v1/auth/rauthy/refresh` y `POST /v1/auth/rauthy/logout`.
- **Consumo atómico en `CacheStore`:** `getAndDelete(key)` con `GETDEL` nativo en `DefaultValkeyCacheStore` y `remove` atómico en `InMemoryCacheStore`, usado por `DefaultValkeyOidcStateStore` sobre hashes `SHA-256(state)` y `SHA-256(handoff_code)`.
- **Configuración fail-fast y red interna Docker:** `RauthyOidcConfig`, `RauthyConfigSectionLoader`, opt-in `JWT_JWKS_ALLOW_INSECURE_INTERNAL` (default `false`, manteniendo `JWT_ISSUER` y `RAUTHY_PUBLIC_BASE_URL` en `https://`), flag `FEATURE_AUTH_RAUTHY_OIDC_ENABLED` (default `false`), cliente `DefaultRauthyOidcClient` sobre `HttpClient(CIO)` y redacción de secretos en `SafeObjectLogFormatter`.
- **Verificación Docker CI y Smoke STG:** nuevo perfil `postgres-valkey-rauthy-oidc` en `DockerEnvMatrixIntegrationSpec` (`testDockerEnvMatrix`), subida de evidencia `docker-env-matrix-evidence` en `.github/workflows/ci.yml`, y script ejecutable `scripts/smoke-stg.sh`.

### Changed
- **Endurecimiento SOLID/DIP en Rauthy OIDC (`0.8.4`):**
  - Extraída la interfaz `PkceProvider` en `:contracts` (`RauthyOidcContracts.kt`) con implementación `DefaultPkceProvider` (antes `PkceGenerator`) inyectada vía Koin en `DomainModule.kt`, eliminando el acoplamiento de `DefaultRauthyOidcAuthService` hacia `infrastructure.auth.rauthy.*` y el parámetro por defecto concreto.
  - Movida la construcción de `HttpClient(CIO)` (con timeouts desde `RauthyOidcConfig`) desde `DefaultRauthyOidcClient.companion` hacia `DomainModule.kt` para eliminar acoplamiento a factory estática en el `companion object`.
  - Documentada en `RauthyConfigSectionLoader.kt` la excepción temporal `object` (consistencia con `SecurityConfigSectionLoader`) con `TODO` para migrar los `*ConfigSectionLoader` a interfaces + `Default*` en Koin (`GEMINI.md §1.2`).
- Versión del servicio actualizada a `0.8.4` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md`, `docs/ROADMAP_AND_VERSIONING.md`, `.env.example` y `docs/TESTING_AND_ENV_MATRIX.md`).

## [0.8.3] - 2026-12-27

### Added
- **Rate limiting combinado IP + dispositivo en `AUTH_ANONYMOUS`:** Etapa 1 por IP pre-body en `RateLimiting.kt` + Etapa 2 por `device_hash` (`RATE_LIMIT_AUTH_ANONYMOUS_DEVICE_RPM`, default `5`) en `DefaultAnonymousSessionService` vía `DistributedRateLimitStore` (respetando `rate_limiting_enabled`, compatible con Valkey y `DefaultInMemoryRateLimitStore`, devolviendo `429 RATE_LIMIT_EXCEEDED` + `Retry-After`).
- **Rotación de `pepper` sin corte (*lazy re-hash* CAS):** soporte opcional de `ANON_DEVICE_HASH_PREVIOUS_PEPPER` (validación fail-fast si es igual al pepper actual y redacción vía `SafeObjectLogFormatter`) + `migrateDeviceHash` / `deleteInactiveByDeviceHash` en `DefaultDeviceBindingStore` sobre el esquema `V3`/`V4` existente.
- **Upgrade real de TTL dinámico (`24 h → 72 h`):** `DefaultAnonymousSessionTtlUpgradeHook` gobernado por `FEATURE_AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED` (default `false`) y `ANON_ACCOUNT_BASE_TTL_HOURS` (default `24`), promoviendo `expires_at` de forma idempotente y monotónica hacia `created_at + 72h` (`extendExpirationIfGreater`) al crear una sala o aceptar una invitación.
- **Pruebas:** suite `AnonymousHardening083Spec` (integrada en `testSqliteLocal`) y casos nuevos en `AnonymousAuthContractsSpec`.

### Changed
- Versión del servicio actualizada a `0.8.3` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md`, `docs/ROADMAP_AND_VERSIONING.md`, `.env.example` y `docs/TESTING_AND_ENV_MATRIX.md`).

## [0.8.2] - 2026-12-27

### Added
- **Evento SSE `session_expiring_soon` y cierre controlado por TTL:** nuevo colaborador `DefaultAnonymousSessionSseMonitor` + `SseStreamFrame.SessionExpiringSoon` (`{ "expires_at": ..., "remaining_seconds": ... }`) con emisión única anti-spam al cruzar `warningThresholdEpochMs` (e inmediata una vez al reconectar en la última hora) y cierre limpio del stream al vencer la sesión.
- **Código autoritativo `401 ANONYMOUS_SESSION_EXPIRED`:** acotado stateless de `exp` del JWT anónimo al TTL restante + claim `account_state="anonymous"` en `DefaultJwtTokenService` / `DefaultAnonymousSessionService`, mapeo a `StandardErrorResponse(code = "ANONYMOUS_SESSION_EXPIRED")` en `Security.kt` y `AuthErrorHandler` (REST, `/v1/auth/refresh` y admisión SSE).
- **Reglas colaborativas al expirar y cableado de locks SSE:** `DefaultAnonymousSessionExpirationHandler` (invocado desde `DefaultAnonymousSessionCleanupJob`) libera locks en todas las salas (`releaseAllForUserAcrossRooms`), mantiene activas salas compartidas y archiva idempotente (`RoomState.ARCHIVED`, sin migración `V5`) salas de creador único; cableado `cardEditLockService = get()` en `DefaultRoomRealtimeService` (`DomainModule.kt`); hook `AnonymousSessionTtlUpgradeHook` (`NoOpAnonymousSessionTtlUpgradeHook`) en `createRoom` y `redeemInvite`.
- **Pruebas y perfil Docker PostgreSQL:** suites `AnonymousSessionExpirationSpec` y `AnonymousSessionExpirationFlowSpec` (en `testSqliteLocal`) + perfil `postgres-valkey-anonymous-auth` en `DockerEnvMatrixIntegrationSpec` (`testDockerEnvMatrix`).

### Changed
- Versión del servicio actualizada a `0.8.2` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md`, `docs/ROADMAP_AND_VERSIONING.md` y `docs/TESTING_AND_ENV_MATRIX.md`).

## [0.8.1] - 2026-12-27

### Added
- **Política stateless `AnonymousSessionTtlPolicy` (`DefaultAnonymousSessionTtlPolicy`):** validación de rango `1..72` horas, cálculo uniforme de `expires_at`, `isExpired` y `warningThresholdEpochMs` (base para `0.8.2` sin eventos SSE aún).
- **Migración dual Flyway `V4__anonymous_auth_sessions_replay_tracking.sql` (SQLite y PostgreSQL) + Replay Detection:** columnas `previous_refresh_token_hash` (nula hasta la primera rotación) y `updated_at_epoch_ms`; en `DefaultAnonymousSessionService.refreshSession`, reutilizar un token anterior revoca la sesión completa, emite alerta de seguridad sin filtrar tokens/hashes y responde `401`.
- **Job asíncrono de limpieza `AnonymousSessionCleanupJob` (`DefaultAnonymousSessionCleanupJob`, `AutoCloseable`):** purga periódica en BD sobre `CoroutineScope` supervisado (cero `runBlocking`, relanza `CancellationException`), cancelación limpia en `ApplicationStopping`, configurado vía `ANON_CLEANUP_INTERVAL_SECONDS` y `ANON_REVOKED_RETENTION_SECONDS`.
- **`AuthProviderManager` (Composite + Strategy):** contratos `AuthProviderKind` (`LOCAL_HMAC`, `RAUTHY_JWKS`, `SUPABASE` reservado), `AuthProviderStrategy` y `AuthProviderManager`, implementaciones `LocalHmacAuthStrategy`, `RauthyJwksAuthStrategy` y `DefaultAuthProviderManager` en `infrastructure/auth/`, configuración fail-fast `AUTH_PROVIDER` (inferencia limpia desde `JWT_MODE`, rechazo fail-fast de `supabase`).
- **Documentación y pruebas:** suite `AnonymousHardeningAndAuthManagerSpec` (integrada en `testSqliteLocal`), tests de replay en `AnonymousAuthRoutesSpec`, referencias en `.env.example`, `docs/TESTING_AND_ENV_MATRIX.md`, `docs/ENVIRONMENT_AND_CONFIG_REFERENCE.md` y `docs/PROCESS_FLOWCHARTS.md`, y documento de diseño técnico cerrado para `0.8.2` en `docs/designs/0.8.2-anonymous-session-lifecycle.md`.

### Changed
- Versión del servicio actualizada a `0.8.1` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md` y `docs/ROADMAP_AND_VERSIONING.md`).

## [0.8.0] - 2026-12-27

### Added
- **Contratos de sesiones anónimas (`:contracts`):** interfaces segregadas `AnonymousSessionService`, `AuthIdentityPort` y `DeviceBindingStore`, junto con DTOs inmutables (`AnonymousSessionRequest`, `RefreshTokenRequest`, `AuthSessionResponse`, `AuthLogoutResponse`, `AnonymousSessionRecord`) y `AnonymousAuthConfig` sanitizados mediante `SafeObjectLogFormatter`.
- **Persistencia dual Flyway `V3__anonymous_auth_sessions.sql` (PostgreSQL y SQLite):** tabla `anonymous_auth_sessions` con `device_hash` (SHA-256 con pepper), `user_id`, `refresh_token_hash`, `created_at_epoch_ms`, `expires_at_epoch_ms` (persistido en BD, no en Valkey) y `revoked_at_epoch_ms`, más `AnonymousAuthSessionsTable` y `DefaultDeviceBindingStore` JDBC no-`suspend`.
- **Endpoints `/v1/auth/*` y seguridad:** `POST /v1/auth/anonymous` (público con `RateLimitProfile.AUTH_ANONYMOUS`), `POST /v1/auth/refresh` (rotación atómica y rechazo `401` tras expirar o revocar) y `POST /v1/auth/logout` (autenticado), gobernados por el feature flag `auth_anonymous_enabled` y configuración fail-fast `ANON_ACCOUNT_TTL_HOURS` (`1..72` h, default `72`).
- **Sanitización de logs y pruebas:** redacción explícita de `/v1/auth/*` en `Logging.kt`, `AnonymousAuthContractsSpec` y `AnonymousAuthRoutesSpec` integrada en `testSqliteLocal`.

### Changed
- Versión del servicio actualizada a `0.8.0` (`gradle.properties`, `VersionInfo.kt`, `CHANGELOG.md` y `docs/ROADMAP_AND_VERSIONING.md`).

## [0.7.9] - 2026-12-27

### Added
- **Fábrica JDBC ↔ R2DBC (`DatabaseRuntimeFactory` / `DefaultDatabaseRuntimeFactory`):** contratos `DbAccessMode` (`JDBC` activo, `R2DBC` reservado), `DatabaseRuntimeHandle` (`AutoCloseable`) y `DatabaseRuntimeFactory` en `:contracts`, con implementación en `infrastructure/db/` conectada en `DatabaseModule`.
- **Configuración fail-fast `DB_ACCESS_MODE`:** soporte en `DatabaseConfigSectionLoader` (default `jdbc`), rechazo explícito con `ConfigValidationException` para `r2dbc` o valores inválidos, sanitización vía `SafeObjectLogFormatter`, documentación en `.env.example` / `docs/TESTING_AND_ENV_MATRIX.md`, y suite `DefaultDatabaseRuntimeFactorySpec`.

### Changed
- Versión del servicio actualizada a `0.7.9` (`gradle.properties` y `docs/ROADMAP_AND_VERSIONING.md`).

## [0.7.8] - 2026-12-27

### Added
- **`M3` (`SafeObjectLogFormatter` CoR + Strategy):** nuevo formateador de redacción (`SecretKeyRedactionLink`, `UrlCredentialsRedactionLink`, `BearerAndJwtRedactionLink`) aplicado en `toString()` de `ConfigContracts.kt` y `FeatureFlagRuntimeContracts.kt`, cubierto por `SafeObjectLogFormatterSpec`.
- **Coordinación SSE de edición concurrente de tarjetas:** `CardEditLockService` / `DefaultCardEditLockService` (lock-free `ConcurrentHashMap` + TTL vía `ClockProvider`, cero `runBlocking`), evento `RoomBroadcastMessage.CardEditLockUpdated` / `SseStreamFrame.CardEditLock` (`card_edit_lock`), liberación automática al desconectarse el cliente en `DefaultRoomRealtimeService`, y suite `CardEditLockServiceSpec`.
- **Documentación JWT segregada y lineal:** nuevas guías autónomas `docs/JWT_MODE_HS256_GUIDE.md` y `docs/JWT_MODE_JWKS_GUIDE.md`, dejando `docs/JWT_AUTH_MODES.md` como índice mínimo de 2 enlaces.

### Changed
- Versión del servicio actualizada a `0.7.8` (`gradle.properties`, `VersionInfo.kt` y `docs/ROADMAP_AND_VERSIONING.md`).

## [0.7.7] - 2026-12-26

### Changed
- **Cierre SOLID `M6`, `M7`, `M8` y límite de `600` líneas por archivo (`GEMINI.md §1.5`):**
  - **`M6` (Seguridad ISP/LSP):** segregado `TokenService` en `TokenIssuer` + `TokenVerifier` (`SecurityContracts.kt`), reemplazado `UnsupportedJwksTokenService` por `DefaultJwksTokenVerifier : TokenVerifier` (eliminando `UnsupportedOperationException`), movido `JwtPrincipalExtractor` desde `plugins/` a `infrastructure/security/` y unificado `ClockProviderAdapter`.
  - **`M8` (Errors, Health, RateLimiting, Security):** movido `isClientDisconnect()` desde `RoomSseRoutes.kt` a `errors/ClientDisconnectSupport.kt`; conectado `HealthCheckPort` en `HealthRoutes.kt` (`/health/ready` reporta `cache = "disabled"` con `200 UP` cuando `REDIS_ENABLED=false` y verifica Valkey cuando `REDIS_ENABLED=true`); convertido `RateLimitProfile` en `enum class` (OCP); migrado el `challenge` `401` de `Security.kt` a `StandardErrorResponse` (`snake_case`).
  - **`M7` (Fail-Fast unificado y descomposición de `DefaultEnvConfigLoader`):** parser booleano estricto único `ConfigParsingContext.parseStrictBoolean` (`true`, `false`, `on`, `off`; cualquier otro valor como `tru`/`yes`/`2` acumula error en `ConfigValidationException`); fábrica sin excepciones `VersionInfoFactory` integrada al acumulador fail-fast; `DefaultEnvConfigLoader` descompuesto en loaders cohesivos por sección (`DatabaseConfigSectionLoader`, `RedisConfigSectionLoader`, `SecurityConfigSectionLoader`, `RuntimePolicySectionLoader`) todos por debajo de 600 líneas.

### Added
- Tareas Gradle multiplataforma `testSqliteLocal` y `testDockerEnvMatrix` (`build.gradle.kts`), suites `EnvConfigMatrixSpec` (incluyendo verificación automática de `≤ 600` líneas por archivo) y `DockerEnvMatrixIntegrationSpec` (4 perfiles: `sqlite-local`, `postgres-valkey-env`, `postgres-valkey-unleash-prod`, `invalid-fail-fast`).
- Documentación operativa en `docs/TESTING_AND_ENV_MATRIX.md`.

## [0.7.6] - 2026-12-26

### Changed
- **Hardening asíncrono de persistencia (`B1`, `M5`):**
  - `TransactionRunner.execute(...)` mantiene su contrato `suspend` despachando sobre un `dbDispatcher = Dispatchers.IO.limitedParallelism(maxPoolSize)` acotado con `MDCContext()` (preservando `requestId` y cancelación estructurada) y cambia el bloque transaccional a `block: TransactionScope.() -> T` no-`suspend`, eliminando por completo `runBlocking` en `DefaultDatabaseFactory` y `DefaultTursoDatabaseProvider`.
  - Retirado `suspend` redundante de los 6 repositorios JDBC (`RoomRepository`, `MemberRepository`, `InviteRepository`, `CardRepository`, `TimelineRepository`, `SettlementRepository` y sus implementaciones `Default*`).
  - Añadido `@Volatile` + sincronización en lifecycle de ambos DB providers, inyección de `(DataSource) -> MigrationRunner` (eliminando instanciación concreta directa de `DefaultFlywayMigrationRunner`), eliminado código muerto `buildPragmaInitSql`, y alineado `DefaultTursoDatabaseProvider` para reportar el nivel real `TransactionIsolation.SERIALIZABLE` en `TransactionScope`.
- **Caché no bloqueante L1 + write-behind L2 y refactorización SOLID de `flags/` (`B2`, `B4`, `M2`, `M4`):**
  - Extraídos `FlagSafetyPolicy` / `DefaultFlagSafetyPolicy` (con denylist actualizada incluyendo `unleash_api_token` y `unleash_api_url`), `FlagRevisionHasher` / `DefaultFlagRevisionHasher` y `FlagSnapshotCache : AutoCloseable`.
  - Renombrados y desacoplados `DefaultEnvBootstrapFlagProviderLink`, `DefaultCachedFlagProviderLink` y `DefaultUnleashFlagProviderLink`, enlazados en `ConfigModule.kt` mediante interfaces y `FlagQualifiers` (sin bindings concretos ni acoplamiento estático a companions).
  - `DefaultCachedFlagProviderLink` reemplaza `runBlocking` en el event loop CIO por lecturas O(1) sobre `ConcurrentHashMap` L1 con TTL vía `ClockProvider`, write-behind asíncrono hacia `CacheStore` en `SupervisorJob` acotado (evitando reescribir cuando `revision` no cambia), `warmUp` no bloqueante en startup usando `CacheKeyBuilder.flagSnapshotKey`, y drenaje limpio `flushAndClose()`.
  - `DefaultUnleashSdkClient` elimina el parámetro sin usar `environmentKeyMapper`, usa `FlagSafetyPolicy` y difiere el arranque de hilos de polling a `start()` invocado tras `databaseLifecycle.init()` y registro de hooks de shutdown.
  - `Application.kt` registra `ApplicationStopping` (drenaje de SSE activos, `flushAndClose()` del caché de flags y `shutdown()` de Unleash) y `ApplicationStopped` antes de inicializar infraestructura, y enruta `RateLimiting` y `RoomSseRoutes` directamente contra `FeatureFlagEvaluator` (corrigiendo también el N+1 de `DefaultFeatureFlagProvider.snapshot()`).
- **Cumplimiento SOLID y `GEMINI.md` (`B5`, `B6`, `B7`, `M4`, `M5`):**
  - Reemplazado singleton `object SqlExceptionMapper` por `interface SqlExceptionMapper` + `class DefaultSqlExceptionMapper` inyectado vía Koin en los 6 repositorios y `SqlPersistenceErrorHandler`.
  - Movida la implementación concreta `StandardZeroKnowledgeGuard` fuera de `:contracts` hacia `application/services/DefaultZeroKnowledgeGuard.kt`.
  - Extraída `interface CacheKeyBuilder` en `:contracts/cache` con `DefaultCacheKeyBuilder` en `infrastructure/redis/` (eliminando inversión de capas `infrastructure → application`).
  - Eliminadas instanciaciones y downcasts concretos directos en `BootstrapRoutes.kt` (evitando además doble evaluación de flags), `StatusPages.kt`, `Security.kt` (`AuthenticatedPrincipalPayload.CLAIM_TOKEN_TYPE`) y `SecurityModule.kt`.
  - `DefaultValkeyCacheStore` e `InMemoryCacheStore` ahora honran `CacheEntryOptions.overwriteExisting = false` (`SET NX EX` / `compute` atómico).
- **Logging asíncrono (`B3`):**
  - `logback.xml` y `logback-prod.xml` envuelven `STDOUT` en `AsyncAppender` (`ASYNC_STDOUT`, `queueSize=1024`, `includeCallerData=false`, `neverBlock=true` en producción y `DefaultShutdownHook`) preservando `requestId` en MDC.

### Fixed
- **Concurrencia, shutdown y seguridad anti-IDOR (`M1`, `M8`):**
  - `DefaultValkeyClientProvider.close()` verifica `Lazy.isInitialized()` antes de cerrar conexiones para evitar abrir conexiones nuevas durante el shutdown.
  - Relanzado explícito de `CancellationException` en `DefaultValkeyClientProvider`, `DefaultValkeyCacheStore`, `DefaultValkeyIdempotencyStore`, `DefaultValkeyRateLimitStore`, `DefaultValkeyRoomEventBroadcaster` y `DefaultRealtimePublisher`.
  - `DefaultRoomRealtimeService` reemplaza `Channel.UNLIMITED` por buffer acotado (`liveBufferCapacity = 256`, protegiendo señales `MemberRevoked`/`RoomDeleted` bajo backpressure) e implementa `close()` (`RoomRealtimeService : AutoCloseable`) para drenar streams SSE activos en `ApplicationStopping`.
  - `DefaultRoomSnapshotService` valida membresía (`findMember` → `403 FORBIDDEN`) antes de existencia de sala (`findById` → `404 NOT_FOUND`), alineándose con `DefaultRoomService.getRoom` y cerrando el oráculo de existencia de `roomId`.

### Added
- Nuevas suites Kotest `AsyncHardeningAndSolidSpec` y `DefaultZeroKnowledgeGuardSpec`; actualizadas `LogbackConfigurationSpec`, `RoomSnapshotRoutesSpec`, `FlagDynamicSimulationSpec`, `EnvBootstrapFlagsSpec`, `UnleashSdkFlagProviderSpec` e `InMemoryValkeyAdaptersSpec`.

## [0.7.5] - 2026-12-26

### Fixed
- **Evaluación dinámica por request en `RateLimiting` y `RoomSseRoutes`:**
  - `Application.configureRateLimiting(...)` ahora acepta `isEnabled: () -> Boolean` (manteniendo `enabled: Boolean` retrocompatible) evaluado en cada request para bypass en caliente cuando `RATE_LIMITING_ENABLED` cambia sin reiniciar Ktor.
  - `RoomSseAdmissionPlugin` (`RoomSseRoutes.kt`) ahora evalúa `isRealtimeEnabled: () -> Boolean` (`SSE_REALTIME_ENABLED`) antes de `authorizeStream` y de comprometer el stream SSE, respondiendo `503 SERVICE_UNAVAILABLE` (sin usar `FLAG_PROVIDER_UNAVAILABLE`) cuando el feature se desactiva intencionalmente.

### Added
- **Harness reusable y suites de simulación dinámica de Feature Flags:**
  - Nuevo `ControllableFlagSimulationHarness` (`src/test/.../flags/ControllableFlagSimulationHarness.kt`) respaldado por `MutableUnleashSdkClient` y `ControllableCacheStore`.
  - Nuevas suites Kotest `FlagDynamicSimulationSpec` (ciclo completo `Unleash → CacheStore → EnvBootstrap → recuperación`, `revision` determinista/rotativa, short-circuit `401`/`403` con caché caliente y éxito parcial `FLAG_TYPE_MISMATCH`) y `ServiceFlagReactionSpec` (reacción en caliente de `RATE_LIMITING_ENABLED`, `E2EE_STRICT_AAD_REQUIRED` vía `StandardZeroKnowledgeGuard`, `SSE_REALTIME_ENABLED` y estabilidad de `GET /v1/rooms/{roomId}/snapshot`).

### Changed
- Versión del servicio actualizada a `0.7.5` (`gradle.properties` y `VersionInfo.kt`), manteniendo `com.miscompras.core:0.8.0` y los símbolos `@Deprecated`.
- Actualizado `docs/ROADMAP_AND_VERSIONING.md` registrando la subfase `4.2.2` (`0.7.5`).

## [0.7.4] - 2026-12-26

### Added
- **Proveedor oficial Unleash JVM SDK (`io.getunleash:unleash-client-java:12.3.3`):**
  - Añadido `unleash = "12.3.3"` en `gradle/libs.versions.toml` e `implementation(libs.unleash.client.java)` únicamente en el módulo principal del BFF (sin contaminar `:contracts`).
  - Nueva configuración fail-fast `UnleashSdkConfig` en `:contracts` (`ConfigContracts.kt` + `DefaultEnvConfigLoader.kt`) con variables `UNLEASH_ENABLED`, `UNLEASH_API_URL`, `UNLEASH_API_TOKEN` (enmascarado en `toString()`), `UNLEASH_APP_NAME`, `UNLEASH_INSTANCE_ID`, `UNLEASH_FETCH_INTERVAL_SECONDS`, `UNLEASH_CONNECT_TIMEOUT_MS` y `UNLEASH_READ_TIMEOUT_MS`.
  - Nuevo puerto `UnleashSdkClient : AutoCloseable` e implementación `DefaultUnleashSdkClient` (`flags/unleash/UnleashSdkClient.kt`) con arranque no bloqueante (`synchronousFetchOnInitialisation(false)`), `UnleashSubscriber` para tracking de readiness/errores (`401`/`403` → `Unauthorized`, timeout → `Timeout`, indisponible → `ProviderUnavailable`), sanitización estricta de `UnleashContext` y mapeo de variantes (`boolean`, `string`, `long`, `json`, `FLAG_TYPE_MISMATCH` por flag).
  - Cierre limpio e idempotente (`unleashSdkClient.shutdown()`) registrado en `ApplicationStopped` de Ktor (`Application.kt`).
  - Nueva suite Kotest `UnleashSdkFlagProviderSpec` y actualización de `Ring0ContractsSpec` y `EnvBootstrapFlagsSpec`.

### Changed
- Reemplazado `DefaultUnleashHttpFlagClient` (`RemoteFlagClient.kt`) por `UnleashSdkClient` detrás de `UnleashFlagProviderLink`; migradas las variables `FLAGS_REMOTE_*` a `UNLEASH_*` manteniendo `FLAGS_PROVIDER_MODE` para futuros proveedores (GrowthBook).
- Cadena CoR en `ConfigModule.kt`: `Unleash → CacheStore → EnvBootstrapFlagProviderLink` cuando `FLAGS_CACHE_ENABLED=true`, o directo `Unleash → EnvBootstrapFlagProviderLink` cuando `FLAGS_CACHE_ENABLED=false` (respetando short-circuit en `Unauthorized` e `Ineligible`).
- Versión del servicio actualizada a `0.7.4` (`gradle.properties` y `VersionInfo.kt`), manteniendo `com.miscompras.core:0.8.0` y los símbolos `@Deprecated` (`FeatureFlagsConfig`, `DefaultFeatureFlagProvider`).

## [0.7.3] - 2026-12-26

### Added
- **Endpoint consistente `GET /v1/rooms/{roomId}/snapshot` sobre `com.miscompras.core:0.8.0`:**
  - Actualizada dependencia `miscompras-core = "0.8.0"` en `gradle/libs.versions.toml` y versión del servicio a `0.7.3` (`gradle.properties` y `VersionInfo`).
  - Nuevo puerto `RoomSnapshotService` + `RoomSnapshotResult` en `:contracts` (`DomainServices.kt`) e implementación `DefaultRoomSnapshotService` registrada en `di/DomainModule.kt`, ejecutando una **única transacción de lectura consistente** (`TransactionMode.ReadOnlyReplica` + `TransactionIsolation.REPEATABLE_READ`) sobre `RoomRepository`, `MemberRepository`, `CardRepository` y `SettlementRepository` sin migraciones SQL ni columnas en claro.
  - Nuevo archivo de rutas `RoomSnapshotRoutes.kt` exponiendo `GET /v1/rooms/{roomId}/snapshot` (`ApiRoutes.ROOM_SNAPSHOT`, `AUTH_JWT`, `API_AUTHENTICATED`, `?includeDeleted=false` por defecto) reutilizando `DomainDtoMappers.kt` (`RoomSnapshotResult.toResponse()` → `GetRoomSnapshotResponse` con `room`, `members`, `cards`, `settlements`, `snapshot_sequence >= room.current_sequence` y `server_time_epoch_ms`).
  - Nuevas suites Kotest `RoomSnapshotRoutesSpec` (unitaria + HTTP `testApplication` en SQLite) y `RoomSnapshotPostgresIntegrationSpec` (Testcontainers PostgreSQL `REPEATABLE_READ`), más cobertura en `Ring0ContractsSpec` y `KoinModulesVerificationSpec`.

### Changed
- Actualizado `docs/ROADMAP_AND_VERSIONING.md` registrando `0.7.3` (`GET /v1/rooms/{roomId}/snapshot`) y difiriendo `POST /reconcile` a `0.7.4` por YAGNI.

## [0.7.2] - 2026-12-26

### Added
- **Adopción de `com.miscompras.core:0.7.1` y cadena CoR Runtime de Feature Flags (`Unleash` → `CacheStore` → `EnvBootstrap`):**
  - Actualizada dependencia `miscompras-core = "0.7.1"` en `gradle/libs.versions.toml` y versión del servicio a `0.7.2` (`gradle.properties` y `VersionInfo`).
  - Nueva configuración fail-fast `FlagProviderMode` (`ENV_ONLY`, `UNLEASH`) y `FeatureFlagRuntimeConfig` en `:contracts` (`ConfigContracts.kt` + `DefaultEnvConfigLoader.kt`) con variables `FLAGS_PROVIDER_MODE`, `FLAGS_REMOTE_API_URL`, `FLAGS_REMOTE_API_TOKEN`, `FLAGS_REMOTE_APP_NAME`, `FLAGS_REMOTE_CONNECT_TIMEOUT_MS`, `FLAGS_REMOTE_REQUEST_TIMEOUT_MS`, `FLAGS_CACHE_ENABLED`, `FLAGS_CACHE_TTL_SECONDS` y `BOOTSTRAP_BACKEND_SECRETS`.
  - Nuevo cliente HTTP cero-SDK `RemoteFlagClient` / `DefaultUnleashHttpFlagClient` y eslabón `UnleashFlagProviderLink` (`flags/remote/`) compatibles con Unleash Frontend/Edge (`/api/frontend`) y Client API (`/api/client/features`), aplicando `PUBLIC_BOOTSTRAP_ALLOWLIST`, filtro anti-secretos y traducción tipada a `FlagAccessException`.
  - Nuevo `CachedFlagProviderLink` (`flags/cache/`) respaldado por `CacheStore` (Valkey/InMemory) para degradación resiliente cuando el proveedor remoto sufre `Offline` o `Timeout`, manteniendo `EnvBootstrapFlagProviderLink` como fallback determinista final.
  - Nuevo `BackendBootstrapSecretVerifier` / `DefaultBackendBootstrapSecretVerifier` (`flags/security/`) con verificación multi-token en tiempo constante para rotación sin downtime de `X-Backend-Bootstrap-Secret` (`BOOTSTRAP_BACKEND_SECRETS` + retrocompatibilidad con `BOOTSTRAP_BACKEND_SECRET`).
  - Ampliadas suites `Ring0ContractsSpec`, `KoinModulesVerificationSpec` y `EnvBootstrapFlagsSpec`.

### Changed
- **Deduplicación *Shared-Core First* (`core:0.7.1`):** eliminados `EnvEnvironmentKeyMapper.kt` y `ScopedFlagManagerFactory.kt` locales; `SharedCoreModule.kt`, `ConfigModule.kt`, `EnvBootstrapFlagProviderLink` y `BootstrapRoutes.kt` consumen directamente `FlagEnvironmentKeyMapper`, `ScopedFlagManagerFactory`, `FlagValueParser`, `FlagPlatform.fromWireOrNull`, `ApiHeaders.FLAG_PLATFORM`, `ApiHeaders.BACKEND_BOOTSTRAP_SECRET` y `ApiQueryParams.PLATFORM` de `com.miscompras.core:0.7.1`.
- Actualizado `docs/ROADMAP_AND_VERSIONING.md` registrando la subfase `4.1.2` (`0.7.2`).

## [0.7.1] - 2026-12-26

### Added
- **Adopción de `com.miscompras.core:0.7.0` y proveedor interno `EnvBootstrapFlagProviderLink` (`flags/`):**
  - Actualizada dependencia `miscompras-core = "0.7.0"` en `gradle/libs.versions.toml` y soporte opcional `-PuseMavenLocalCore=true` en `build-logic` (`MiscomprasCoreRepositoriesPlugin`) para resolución local temporal mientras se publica `0.7.0` en GitHub Packages (en ramas protegidas/CI se debe resolver desde GitHub Packages sin `-PuseMavenLocalCore=true`).
  - Nuevo paquete desacoplado `flags/` sin SDKs externos:
    - `EnvEnvironmentKeyMapper` / `DefaultEnvEnvironmentKeyMapper` configurable vía `ConfigSource` (`FLAGS_ENV_ALIAS_*`, `FLAGS_ENV_KEY_*`) manteniendo `FlagEnvironment` acotado a `DEV`, `STAGING`, `PROD` (con fallback `DEV` para pruebas/QA).
    - `EnvBootstrapFlagProviderLink : FlagProviderLink` (`sourceName = "env-bootstrap"`) alimentado desde `ConfigSource` + `BackendFeatureFlag` usando **claves planas exactas** (`wireKey`, ej. `sse_realtime_enabled`, sin forzar prefijos de acción ni `$scope.`), allowlist pública explícita para `FlagPlatform.MOBILE`, exclusión estricta de secretos/URLs de conexión/`EncryptedEnvelope`, manejo descriptivo no bloqueante ante mismatch de `environment`, `revision` determinista SHA-256 y reporte parcial per-flag `FlagEntry.Failed` (`FLAG_TYPE_MISMATCH`) sin tumbar el snapshot con `403`.
    - `ScopedFlagManagerFactory` y bindings Koin (`FlagQualifiers.BOOTSTRAP_SCOPED_FLAGS`, `FlagQualifiers.BACKEND_SCOPED_FLAGS`, `FlagQualifiers.FLAG_ACCESS_ERROR_LINK`) enlazando `:shared-domain` exclusivamente en `di/SharedCoreModule.kt`.
  - Integración aditiva de `flagSnapshot` en `GET /v1/bootstrap/config` (`BootstrapConfigDto`), manteniendo operativos los campos `@Deprecated` (`FeatureFlagsConfig`) para compatibilidad `0.6.x`/`0.7.x`, filtrando por `FlagPlatform.MOBILE` + allowlist pública (y resguardo `X-Backend-Bootstrap-Secret` para `platform=BACKEND`).
  - Nuevo adaptador `FlagAccessErrorHandler` en `errors/` integrado en `DefaultErrorHandlerChainFactory` / `StatusPages` delegando en `DefaultFlagAccessErrorHandlerLink` para proyectar `FlagAccessException` a `StandardErrorResponse` (`snake_case`, con `Retry-After`): `Unauthorized` → `401`, `Ineligible` → `403`, `Offline` → `503`, `Timeout` → `504`, `ProviderUnavailable` → `503`.
  - Nueva suite Kotest `EnvBootstrapFlagsSpec` y actualización de `KoinModulesVerificationSpec`.

### Deprecated
- Marcado `DefaultFeatureFlagProvider` como `@Deprecated` (junto con `FeatureFlagsConfig` de `core:0.7.0`), apuntando a `FeatureFlagEvaluator` / `ScopedFlagManager` respaldados por `EnvBootstrapFlagProviderLink`. Su retiro queda programado para `0.8.x` / `0.9.x` cuando Mobile y BFF consuman exclusivamente `FlagSnapshot`.

### Changed
- Centralizadas las constantes `VersionInfo.DEFAULT_SERVICE_VERSION` (`0.7.1`) y `VersionInfo.DEFAULT_CORE_VERSION` (`0.7.0`) eliminando el drift previo (`0.6.5` / `0.6.1`) en `AppConfig` y `DefaultEnvConfigLoader`.
- Corregida la normalización case-insensitive de prefijos de entorno en `DefaultHierarchicalConfigSource.getAllWithPrefix`.
- Actualizado `docs/ROADMAP_AND_VERSIONING.md` registrando `0.7.0` (adopción core) y `0.7.1` (`EnvBootstrapFlagProviderLink`).

## [0.6.7] - 2026-12-26

### Added
- **Hardening `installDist` con BuildKit Secrets y publicación `linux/amd64` en GHCR (`3c496c7`):**
  - Endurecido `.dockerignore` excluyendo `.env`, `.env.*`, `.git/`, `.github/`, `build/`, `proposals/`, `docs/`, `*.jks`, `*.p12`, `*.pem`, `*.key` y `local.properties`.
  - Actualizado `Dockerfile` eliminando `ARG GPR_USER` / `ARG GPR_KEY` y montando credenciales Maven exclusivamente vía **BuildKit Secrets** (`--mount=type=secret,id=gpr_user,required=false` / `gpr_key`), permisos de solo lectura (`0444`/`0555`) sobre `/app/lib`, usuario no-root `appuser` (`10001`), `HEALTHCHECK` dinámico y etiquetas OCI (`org.opencontainers.image.*`).
  - Actualizado `compose.yml` para pasar `gpr_user` y `gpr_key` vía `build.secrets` leyendo desde variables de entorno locales sin fricción.
  - Nuevo workflow `.github/workflows/ghcr-publish.yml` (`push` en `main` y `docker/*`, `workflow_dispatch`, permisos `contents: read` + `packages: write`): construye `linux/amd64` localmente con BuildKit secrets, escanea con **Trivy** (`vuln,secret`, `CRITICAL`, `ignore-unfixed: true`, `exit-code: 1`) y solo publica en `ghcr.io/<owner>/miscompras-backend-srv` si el escaneo pasa (`:PROD`, `:<version>`, `:sha-<short>` en `main`; `:<branch-slug>`, `:sha-<short>` en `docker/*`).
  - Documentado en `DEPLOYMENT.md` el despliegue desde GHCR público (y notas para modo privado/PAT), proxy **Caddy** con `flush_interval -1` para SSE + TLS (`JWT_JWKS_URL`) y auditoría local con `docker history --no-trunc`.

### Changed
- Cerrada la serie de hardening `0.6.x` en `docs/ROADMAP_AND_VERSIONING.md` (manteniendo `com.miscompras.core:0.6.1`) preparando la transición a Fase 4 (`0.7.x`).

## [0.6.6] - 2026-12-25

### Added
- **Auditoría de paridad, brechas SQL y riesgo Turso/SQLite (`b572b43`):**
  - Creado [`docs/adr/ADR-0.6.6-turso-sqlite-parity-assessment.md`](docs/adr/ADR-0.6.6-turso-sqlite-parity-assessment.md) auditando migraciones Flyway (`V1`/`V2`), `DefaultTursoDatabaseProvider`, `DefaultDatabaseFactory`, `SqlExceptionMapper`, `SqlPersistenceErrorHandler` y los 6 repositorios Exposed.
  - **Decisión recomendada (Opción B):** operar PostgreSQL-only (PostgreSQL 17 / Supabase Pooler `:5432`/`:6543`) en Staging y Producción, mantener `TURSO_LIBSQL` acotado a SQLite local (`jdbc:sqlite:`) para dev/tests rápidos y pausar Turso remoto (`libsql://`) bajo compuerta Go/No-Go hasta `0.7.x`.
  - Actualizado `docs/ROADMAP_AND_VERSIONING.md` con el cierre de `0.6.6` y dejando `0.6.7` listo para el hardening de `installDist` y Docker Hub público (sin modificar código `.kt`, Gradle, Docker ni migraciones SQL).

## [0.6.5] - 2026-12-25

### Added
- **Manejo centralizado de errores con Chain of Responsibility sobre `com.miscompras.core:0.6.1` (`15e4f75`):**
  - Actualizado `miscompras-core = "0.6.1"` en `gradle/libs.versions.toml` consumiendo `StandardErrorResponse`, `ErrorCategory`, `StandardErrorCodes`, `ApiErrorCode.toErrorCategory()` y `ErrorHandlerChainLink`.
  - Nuevo paquete `errors/` con modelos (`ErrorLogSeverity`, `ErrorHandlingContext`, `ErrorHandlingOutcome`), 9 manejadores especializados ordenados (`SseClientDisconnectErrorHandler`, `RateLimitErrorHandler`, `AuthErrorHandler`, `ValidationErrorHandler`, `ConflictErrorHandler`, `NotFoundErrorHandler`, `SqlPersistenceErrorHandler`, `DependencyErrorHandler`, `DefaultFallbackErrorHandler`) y ensamblador `ErrorHandlerChainFactory` / `DefaultErrorHandlerChainFactory` registrado en `di/ErrorHandlingModule.kt`.
  - Suite `ErrorHandlerChainSpec` verificando precedencia, cortocircuito, `SilentDisconnect`, fallback Zero-Knowledge `500` y serialización JSON `snake_case` (`request_id`, `retry_after_seconds`).
- **Desconexión limpia condicional de clientes SSE (`f00aa58`):**
  - Añadido `Throwable.isClientDisconnect()` y `sendSseEventHandlingDisconnect(...)` en `RoomSseRoutes.kt` (con cobertura en `RoomSseDisconnectSpec`) para cerrar el stream SSE en `DEBUG` ante `ClosedWriteChannelException`/`ChannelWriteException`/`IOException` de socket sin enmascarar errores reales ni `CancellationException`.

### Changed
- `StatusPages.kt` refactorizado para delegar todas las excepciones y códigos HTTP a `errorHandlerChain.handle(cause, context)` emitiendo `StandardErrorResponse` uniforme y relanzando `CancellationException` antes de entrar a la cadena.
- Alineado el roadmap `0.6.x` en `docs/ROADMAP_AND_VERSIONING.md` (`0.6.5` CoR de errores, `0.6.6` evaluación Turso/SQLite y `0.6.7` hardening Docker Hub).

## [0.6.4] - 2026-12-25

### Added
- **Soporte de `FLYWAY_DATABASE_URL` y detección preventiva para Supabase Pooler (`6906e47`):**
  - Añadido `flywayUrl: String? = null` y `effectiveFlywayUrl` en `DatabaseEngineConfig.Postgres` (`:contracts`) con fallback automático a `DATABASE_URL`.
  - `DefaultDatabaseFactory` ejecuta Flyway sobre un pool temporal dedicado (`maximumPoolSize = 1`, `isAutoCommit = true`) que se cierra inmediatamente tras migrar cuando `FLYWAY_DATABASE_URL` difiere de `DATABASE_URL`, evitando retener conexiones del Session Pooler (`:5432`).
  - `DefaultEnvConfigLoader` valida el esquema `jdbc:postgresql://` de `FLYWAY_DATABASE_URL` y emite un `WARN` (sin abortar arranque local) cuando `DATABASE_URL` apunta a `:6543` sin `prepareThreshold=0`.
  - Documentados los ejemplos de Session Pooler (`:5432`) y Transaction Pooler (`:6543` + `?prepareThreshold=0&sslmode=require`) en `.env.example` y el checklist de regresión en vivo (Rauthy + Supabase Pooler) en `DEPLOYMENT.md`.
  - Añadidas suites `DatabasePoolerConfigSpec` (unidad) y `SupabasePoolerPrepareThresholdIntegrationSpec` (Testcontainers `postgres:17-alpine` con `?prepareThreshold=0`, `SELECT ... FOR UPDATE` y optimistic locking `409`).
- **Regresión de `JWT_MODE=jwks` y rotación de llaves Rauthy (`5a30981`):**
  - Endurecida la validación fail-fast de `JWT_MODE=jwks` (URI válido y HTTPS obligatorio en `staging`/`production`).
  - Añadida suite E2E `JwksRauthyRegressionSpec` contra servidor Ktor JWKS embebido validando token válido (`kid-1`), rechazos `401` y rotación de llaves en caliente (`kid-2`).
- **Colección Postman sanitizada y documentada (`6906e47`):**
  - Añadido `docs/postman/` (`README.md`, colección v0.6.1 y entorno local con `jwtSecret` vacío) e ignorado `proposals/` en `.gitignore`.

## [0.6.3] - 2026-12-25

### Added
- **Observabilidad y logging estructurado JSON activable sin `<if>` (`a313f6b`):**
  - Añadido `src/main/resources/logback-prod.xml` usando `ch.qos.logback.classic.encoder.JsonEncoder` nativo de Logback `1.6.10` (cero dependencias nuevas, cero Janino, escape automático de saltos de línea contra Log Injection), `LOG_LEVEL` con fallback seguro a `INFO` y soporte de `LOG_LEVEL=DEBUG` en local.
  - Activación sin recompilar vía variable `LOGBACK_CONFIG` (`-Dlogback.configurationFile=${LOGBACK_CONFIG:-logback.xml}`) en `Dockerfile`, `compose.yml` y `.env.example`.
  - Rotación de logs Docker (`logging: driver: json-file`, `max-size: "10m"`, `max-file: "3"`) en el servicio `app` de `compose.yml`.
  - Suite unitaria `LogbackConfigurationSpec` validando `logback.xml` y `logback-prod.xml` con `JoranConfigurator` (cero warnings/errores en `StatusManager`, MDC y escape JSON).

### Changed
- `src/main/resources/logback.xml` actualizado a `LOG_LEVEL` por defecto `DEBUG` en local y añadido `<logger name="Exposed" level="INFO"/>` en ambos archivos Logback para evitar fugas de `EncryptedEnvelope` en SQL bajo `DEBUG`.

## [0.6.2] - 2026-12-25

### Changed
- **`DatabaseEngine.fromEnv` (`:contracts`):** ampliados los alias aceptados y documentados en `.env.example` a `POSTGRESQL | TURSO (TURSOSQL) | SQLITE`, manteniendo compatibilidad con `TURSO_LIBSQL` y actualización de versión de servicio a `0.6.2` (consumiendo `com.miscompras.core:0.6.0`).

## [0.6.1] - 2026-12-25

### Changed
- **Empaquetado Docker Multi-Stage con BuildKit y `installDist` en capas (`Dockerfile`, `.dockerignore`):**
  - Reemplazado el empaquetado monolítico por un `Dockerfile` (`# syntax=docker/dockerfile:1.7`) de 2 etapas con BuildKit cache mounts (`/root/.gradle/caches` y `/root/.gradle/wrapper`) y separación de capas `/dist/libs-deps/` (dependencias estables) y `/dist/libs-app/` (`contracts` + `miscompras-backend-srv`, ~1.07 MB), ejecutando `java` como PID 1 con usuario no-root `appuser` (UID `10001`) y `JAVA_OPTS` optimizado para `< 150 MB RAM`.
  - `.dockerignore` ampliado excluyendo tests, docs, `proposals/`, `compose.yml` y `deploy/` para no invalidar la caché de imagen.
- **Estándar moderno `compose.yml` (Compose Specification sin `version:`) y paridad Testcontainers `2.0.5`:**
  - Renombrado `docker-compose.yml` → `compose.yml` y `deploy/docker-compose.valkey.local.yml` → `deploy/compose.valkey.local.yml` con `name: miscompras`, red bridge auto-creable `${COMPOSE_PROJECT_NAME:-miscompras}-net`, volumen único `${COMPOSE_PROJECT_NAME:-miscompras}-postgres-data`, `postgres:17-alpine` (arranque ligero `shared_buffers=128MB`, `max_connections=100`), `valkey/valkey:9.2.2-alpine` efímero (`--save "" --appendonly no`, servicio `valkey:`), servicio `app:` (`container_name: miscompras-bff-app`) con `REDIS_URI=redis://valkey:6379/0` y `JAVA_OPTS` configurables.
  - `IntegrationContainersSupport.kt` alineado 1:1 a `postgres:17-alpine` y `valkey/valkey:9.2.2-alpine`.
- **Unificación de `DatabaseEngine` + fixes de contenedor (`logback.xml`, `compose.yml`):**
  - Añadido `DatabaseEngine.fromEnv(...)` (fail-fast sobre `POSTGRESQL`/`TURSO_LIBSQL`/`sqlite`) y `typealias DatabaseConfig = DatabaseEngineConfig` en `:contracts`; `DefaultEnvConfigLoader` soporta `DATABASE_ENGINE` (con fallback a `DB_ENGINE`).
  - Eliminado el bloque `<if>` deprecado de `src/main/resources/logback.xml` para garantizar salida de logs `STDOUT` en Docker Desktop, y parametrizados los `container_name` en `compose.yml` (`${COMPOSE_PROJECT_NAME:-miscompras}-bff-app`, `-postgres`, `-valkey`) con puerto dinámico `${PORT:-8080}:${PORT:-8080}`.
  - Documentado el plan `0.6.2+` (Runtime Config & Feature Flag Manager preparado para **Unleash** / **GrowthBook**) en `docs/ROADMAP_AND_VERSIONING.md`.

### Added
- Plantilla completa [`.env.example`](.env.example) sincronizada 1:1 con `DefaultEnvConfigLoader.kt`, `FeatureFlagContracts.kt` y `compose.yml`.
- Guía operativa lineal paso a paso [`docs/how-to/LOCAL_DOCKER_DESKTOP_TESTING.md`](docs/how-to/LOCAL_DOCKER_DESKTOP_TESTING.md) (Modo A/B en Docker Desktop, generación de JWT `HMAC256`, smoke test `curl` REST + SSE, catálogo de los 25 endpoints y troubleshooting), enlazada desde `README.md` y `TESTING.md`.

## [0.6.0] - 2026-12-25

### Added
- **Fase 3.3 — API REST Core Zero-Knowledge (25 endpoints), Idempotencia HTTP Canónica, Rate Limiting de 3 Niveles e Integración Testcontainers `2.0.5`:**
  - Actualizado `miscompras-core = "0.6.0"` en `gradle/libs.versions.toml` consumiendo todos los DTOs REST, rutas (`ApiRoutes.*`), headers (`ApiHeaders.*`), query params (`ApiQueryParams.*`) y códigos de error (`ApiErrorCode.*`) directamente desde GitHub Packages.
  - **Idempotencia HTTP canónica (`routes/IdempotencyRouteSupport.kt`):** exige `ApiHeaders.IDEMPOTENCY_KEY` (`<= 128` chars sin caracteres de control → `422`), acota el tamaño de lectura del cuerpo (`envelopePolicy.maxPayloadBytes` + margen JSON → `413`), deserializa con `createCoreJson()` antes de tocar Valkey (`400 INVALID_PAYLOAD`), calcula `routeKey` y `requestHash` (SHA-256) sobre `método HTTP + path concreto resuelto + query string ordenada lexicográficamente + rawRequestBody`, soporta `200`/`201` JSON y `204 No Content`, y agrega `ApiHeaders.IDEMPOTENCY_REPLAYED = "true"` en replays (expuesto también en CORS en `HttpSecurity.kt`).
  - **6 módulos de rutas REST delgadas (25 endpoints) + mappers Zero-Knowledge (`routes/mappers/DomainDtoMappers.kt`):**
    - `RoomRoutes.kt` (6), `MemberRoutes.kt` (4), `InviteRoutes.kt` (4, con TTL corto de `90s` en `POST /v1/rooms/{roomId}/invites` para no retener `rawToken` 24h en Valkey), `CardRoutes.kt` (6), `TimelineRoutes.kt` (1, validando `afterSequence` y `limit` contra `PaginationLimitsConfig` → `422`), `SettlementRoutes.kt` (4, validando `paymentStatus` → `422`), registrados en `Application.kt` sin exponer `tokenHash` ni `encryptedMemberKey`.
  - **Rate Limiting distribuido en 3 perfiles (`RateLimiting.kt`):** `API_AUTHENTICATED` (`120 rpm`, `GET` + SSE), `API_MUTATIONS` (`60 rpm`, `POST`/`PATCH`/`DELETE`) y `AUTH_STRICT` (`20 rpm`, `POST /v1/invites/redeem` por `userId` con fallback a IP).
  - **Suite de rutas y unidad (`src/test/kotlin`):** `RestApiRoutesSpec` (flujo E2E de los 25 endpoints, idempotencia real, conflicto `DELETE` por query `expectedVersion`, `4xx` release, anti-IDOR y no-fuga de secretos), `SqlExceptionMapperSpec`, ampliación de `IdempotencyCoordinatorSpec` y `SecurityPluginsSpec`.
  - **Suite de integración real con Testcontainers `2.0.5` (`src/integrationTest/kotlin`):** `IntegrationContainersSupport`, `ValkeyAdaptersIntegrationSpec` (`valkey/valkey:8-alpine` validando Lua CAS/CAD, `INCR`+`PEXPIRE`, caché y Pub/Sub) y `PostgresAndE2eRestSseIntegrationSpec` (`postgres:16-alpine` + `valkey/valkey:8-alpine` validando `/health/ready`, flujo E2E REST → Pub/Sub → SSE, timeline replay y mutaciones concurrentes sobre `rooms.current_sequence`).
  - Workflow de CI `.github/workflows/ci.yml` en `ubuntu-latest` ejecutando verificación offline y luego `./gradlew integrationTest` con Docker.

### Changed
- **Política de idempotencia en `DefaultIdempotencyCoordinator.kt`:** solo persiste respuestas `2xx` en `COMPLETED`; ante cualquier `4xx`, `5xx`, excepción inesperada o cancelación de corrutina ejecuta `release(...)` dentro de `withContext(NonCancellable) { runCatching { ... } }`; añadido `completedTtlSecondsOverride: Long? = null` en `IdempotencyCoordinator.execute(...)`.
- **Concurrencia dual PostgreSQL + SQLite/Turso:** `DefaultDatabaseFactory.kt` (PostgreSQL) actualizado a `TRANSACTION_READ_COMMITTED` (conservando `WAL` + `busy_timeout` en SQLite/Turso) y `SqlExceptionMapper.kt` mapeando contención de PostgreSQL (`40001`, `40P01`) y SQLite (`5`, `6`, `517`, `SQLITE_BUSY`/`SQLITE_LOCKED`/`database is locked`) a `503 SERVICE_UNAVAILABLE` (`retryable = true`).
- Corregidas coordenadas de Testcontainers `2.0.5` en `gradle/libs.versions.toml` (`org.testcontainers:testcontainers-postgresql`, `org.testcontainers:testcontainers-junit-jupiter`), desacoplado `./gradlew check` (100% offline) de `./gradlew integrationTest` en `build.gradle.kts`, alineado `compose.yml` a `valkey/valkey:8-alpine` + `GPR_OWNER=linkfalcon0921` y actualizados `DEFAULT_SERVICE_VERSION` / `DEFAULT_CORE_VERSION` a `"0.6.0"`.

## [0.5.0] - 2026-12-25

### Added
- **Fase 3.2 — Rauthy OIDC JWKS (`RS256`) Dual-Mode JWT y Streaming SSE Zero-Knowledge (`ApiRoutes.ROOM_STREAM`):**
  - Actualizado `miscompras-core = "0.5.0"` en `gradle/libs.versions.toml` consumiendo `RealtimeEventEnvelope`, `RealtimeHeartbeatPayload`, `RealtimeResyncRequiredPayload`, `SseEventNames`, `ApiHeaders.LAST_EVENT_ID`, `ApiQueryParams.AFTER_SEQUENCE` y `ApiRoutes.ROOM_STREAM`; declarados `com.auth0:jwks-rsa:0.24.2` y `ktorLibs.client.sse`.
  - `JwtMode` (`HMAC` / `JWKS`), `JwtConfig` dual fail-fast (exigiendo `JWT_MODE=jwks` y `https://` en `AppEnvironment.PRODUCTION`) y `SseConfig` (`heartbeatIntervalSeconds = 25`, `replayPageLimit`) en `:contracts` (`ConfigContracts.kt`) y `DefaultEnvConfigLoader.kt`.
  - Desacoplamiento de verificación y emisión JWT: `DefaultJwksJwtVerifierProvider` (`Algorithm.RSA256(RSAKeyProvider)` con `JwkProviderBuilder`, caché, rate limit, timeouts HTTP 2–3 s y `ClockProvider`), `UnsupportedJwksTokenService` en modo `JWKS` y validación dual en `Security.kt` (claims Rauthy con `typ` en payload, rechazo explícito de `Refresh`/`ID` y `tokenId` determinista Zero-Knowledge cuando falta `jti`).
  - Contratos internos de streaming en `:contracts` (`RealtimeContracts.kt`): `RoomBroadcastMessage` (`TimelineEvent`, `MemberRevoked`, `RoomDeleted`), `RealtimePublisherPort`, `AuthorizedSseSession`, `SseStreamFrame` y `RoomRealtimeService`.
  - `DefaultRoomRealtimeService` (admisión pre-SSE anti-IDOR `403`/`404`/`422`, cursor por defecto solo en vivo, replay sin huecos, continuidad estricta ante reordenamiento Pub/Sub, cierre activo ante `MemberRevoked`/`RoomDeleted` y heartbeats periódicos) y `DefaultRealtimePublisher` (publicación post-commit best-effort en `Room`, `Member`, `Invite.redeemInvite`, `Card` y `Settlement`).
  - Ruta Ktor SSE `GET /v1/rooms/{roomId}/stream` (`RoomSseRoutes.kt`) con plugin pre-SSE `on(AuthenticationChecked)`, headers `Cache-Control: no-cache` y `X-Accel-Buffering: no`, autenticación JWT y rate limit distribuido `API_AUTHENTICATED`.
  - Guía operativa [`docs/how-to/RAUTHY_OIDC_JWKS_DOKPLOY.md`](docs/how-to/RAUTHY_OIDC_JWKS_DOKPLOY.md) enlazada desde `README.md`, y actualización de `docs/PHASE_3_STATELESS_BFF_PLAN.md` y `docs/ROADMAP_AND_VERSIONING.md`.
  - Suites Kotest `JwksVerifierSpec` (par RSA + servidor HTTP mock de `/.well-known/jwks.json`, rotación de `kid` y rechazo de claims/firmas) y `RoomSseRoutesSpec` (`testApplication` + `ktorLibs.client.sse`), además de actualización de `KoinModulesVerificationSpec` y `ConfigContractsSpec`.

### Fixed
- Sincronización por canal en suscripción/desuscripción de `DefaultValkeyRoomEventBroadcaster`, limpieza de canales vacíos en `InMemoryRoomEventBroadcaster` y alineación de `DEFAULT_SERVICE_VERSION` / `DEFAULT_CORE_VERSION` a `"0.5.0"` en `DefaultEnvConfigLoader.kt`.

## [0.4.0] - 2026-12-25

### Added
- **Fase 3.1 — Estado Distribuido con Valkey (Lettuce `7.9.0.RELEASE`), Idempotencia Atómica, Pub/Sub y Rate Limiting Distribuido:**
  - Actualizado `miscompras-core = "0.4.0"` en `gradle/libs.versions.toml` consumiendo `ApiHeaders.IDEMPOTENCY_KEY`, `ApiHeaders.RETRY_AFTER`, `ApiErrorCode.IDEMPOTENCY_CONFLICT` y `ApiErrorCode.IDEMPOTENCY_IN_PROGRESS`.
  - `RedisConfig` con validación fail-fast en `:contracts` (`ConfigContracts.kt` + `DefaultEnvConfigLoader.kt`) reemplazando `CacheEngineConfig`.
  - Puertos puros en `:contracts`: `IdempotencyStore` (`acquire`/`complete`/`release`/`find`), `IdempotencyCoordinator`, `DistributedRateLimitStore` (`RateLimitDecision`) y helpers `AppError.Conflict.idempotencyConflict` / `idempotencyInProgress`.
  - Coordinación de aplicación (`application/services/`): `CacheKeyBuilder` (`mc:{env}:...`) y `DefaultIdempotencyCoordinator` (`SHA-256`, `ownerToken`, replay `COMPLETED`, `409` en conflicto/`IN_PROGRESS` y liberación en `5xx`).
  - Adaptadores Valkey/Lettuce (`infrastructure/redis/`): `DefaultValkeyClientProvider` (conexión de comandos y `StatefulRedisPubSubConnection` dedicada), `DefaultValkeyCacheStore`, `DefaultValkeyIdempotencyStore` (scripts Lua `compare-and-set` / `compare-and-delete` por `ownerToken`), `DefaultValkeyRoomEventBroadcaster` (con reconexión y re-suscripción automática de canales activos) y `DefaultValkeyRateLimitStore` (script Lua atómico `INCR` + `PEXPIRE` + `PTTL`).
  - Adaptadores `InMemory` thread-safe deterministas con `ClockProvider` cuando `REDIS_ENABLED=false` (`InMemoryCacheStore`, `InMemoryIdempotencyStore`, `InMemoryRoomEventBroadcaster`, `InMemoryRateLimitStore`), enlazados en `di/RedisModule.kt`.
  - `RateLimiting.kt` conectado a `DistributedRateLimitStore` manteniendo perfiles `PUBLIC_BOOTSTRAP`, `AUTH_STRICT` y `API_AUTHENTICATED` (excluyendo `/health/*`) y usando `ApiHeaders.RETRY_AFTER`.
  - Suites Kotest `IdempotencyCoordinatorSpec`, `InMemoryValkeyAdaptersSpec`, `KoinModulesVerificationSpec` y `BootstrapAndHealthRoutesSpec` (incluyendo `/health/ready` `503` ante fallo de Valkey).

## [0.3.4] - 2026-12-25

### Changed
- Actualizado `actions/checkout` de `v4` a `v7.0.1` en todos los workflows de GitHub Actions (`.github/workflows/`).

## [0.3.3] - 2026-12-25

### Changed
- **Alineación de contratos compartidos con `miscompras-shared-core` `0.3.0`:**
  - Actualizado `miscompras-core = "0.3.0"` en `gradle/libs.versions.toml`.
  - Eliminados de `:contracts` los tipos duplicados migrados a Core (`ValidationViolation`, `LifecyclePolicyConfig`, `LifecyclePolicyValidator`, `StandardLifecyclePolicyValidator`, y strings de estado de miembro), adoptando `com.miscompras.core.models.ValidationViolation`, `com.miscompras.core.models.MemberStatus`, `com.miscompras.core.contracts.ApiHeaders.REQUEST_ID` y `com.miscompras.core.contracts.domain.LifecyclePolicyValidator`.
  - Enlazado `DefaultLifecyclePolicyValidator` contra `LifecyclePolicyValidator` exclusivamente en `di/SharedCoreModule.kt` (único punto con imports de `:shared-domain`).
  - Servicios de dominio (`DefaultRoomService`, `DefaultInviteService`, `DefaultCardService`, `DefaultSettlementService`) actualizados a los nuevos códigos granulares de `ApiErrorCode` (`OPTIMISTIC_LOCK_CONFLICT`, `ALREADY_ROOM_MEMBER`, `SELF_SETTLEMENT_NOT_ALLOWED`, `CARD_IMMUTABLE_RECORD`, `SETTLEMENT_IMMUTABLE_RECORD`).

## [0.3.2] - 2026-12-24

### Added
- **Fase 2.3 — Repositorios Exposed `1.6.2` y Servicios de Dominio (Anillo 2):**
  - Contratos puros alineados 1:1 con el esquema `V2` en `contracts/.../DomainRepositories.kt` (`RoomRecord`, `RoomMemberRecord`, `RoomInviteRecord`, `CardRecord`, `TimelineEventRecord`, `SettlementRecord`, `incrementAndGetSequence`, optimistic locking `expectedVersion`, `findByTokenHash`, `restore` con cooldown, `settlementId`/`isImmutable`/`version`) y nuevos contratos de servicios/comandos en `contracts/.../DomainServices.kt`.
  - `SqlExceptionMapper.kt` traduciendo códigos SQLite (`2067`, `1555`, `787`, `275`, `1299`, fallback `19`) y SQLStates de PostgreSQL (`23505`, `23503`, `23514`, `23502`) a `BackendDomainException` (`Conflict`, `Validation`, `Unexpected`) con log interno estructurado y cero fuga de tablas, columnas, constraints o SQL.
  - 6 repositorios concretos Exposed `1.6.2` DSL tipado (cero SQL interpolado) en `infrastructure/db/repositories/`: `DefaultRoomRepository`, `DefaultMemberRepository`, `DefaultInviteRepository`, `DefaultCardRepository`, `DefaultTimelineRepository` y `DefaultSettlementRepository`.
  - 6 servicios de dominio `Default*` en `application/services/`: `DefaultRoomService`, `DefaultMemberService`, `DefaultInviteService` (generación de token con `SecureRandom` + almacenamiento exclusivo de `SHA-256` hex `token_hash`), `DefaultCardService` (`ZeroKnowledgeGuard`, `CONFLICT_DELETE_WINS`, cooldown de restauración), `DefaultTimelineService` (`ReadOnlyReplica` + paginación por cursor) y `DefaultSettlementService` (validación `payer != payee` e inmutabilidad).
  - Módulos Koin dedicados `di/RepositoryModule.kt` y `di/DomainModule.kt` integrados en `KoinConfiguration.kt` y validados en `KoinModulesVerificationSpec`.
  - Suite Kotest real `DomainRepositoriesAndServicesSpec` sobre SQLite/Turso `V2` + test de regresión `TransactionMode.ReadOnlyReplica` en `TursoDatabaseProviderSpec`.

### Fixed
- `DefaultTursoDatabaseProvider.kt` mantiene `readOnly = false` en `org.sqlite.JDBC` al ejecutar `TransactionMode.ReadOnlyReplica`, evitando `SQLiteException` al intentar alterar `connection.isReadOnly` sobre una conexión abierta (manteniendo `readOnly = true` intacto en PostgreSQL).

## [0.3.1] - 2026-12-24

### Added
- **Fase 2.2 — Seguridad Ktor y JWT:**
  - Contratos puros reforzados en `:contracts`: `AuthenticatedPrincipalPayload` minimalista Zero-Knowledge (`userId`, `tokenId`, `typ`, `iat`, `exp`, sin PII ni datos de salas), `TokenVerificationResult` con `AppError.Unauthorized` tipado (`token_expired` vs `token_invalid`), `AppError.MethodNotAllowed`, `SecurityConfig`, validaciones fail-fast en `JwtConfig` (`>= 32` bytes, `leewaySeconds` `0..5`), `CorsConfig`, `RateLimitConfig` (`publicBootstrapRequestsPerMinute`, `refillPeriodSeconds`) y `AppConfig`, más suite `ConfigContractsSpec`.
  - Implementación `DefaultJwtTokenService` (alias `JwtTokenService`) en `infrastructure/security/JwtTokenService.kt` con HMAC-SHA256, `ClockProvider` determinista (`iat`, `nbf`, `exp`), `IdGenerator` para `jti`, claim `typ="access"` y verificación sin fugas internas, enlazada en `di/SecurityModule.kt`.
  - Plugin modular `HttpSecurity.kt` (`ForwardedHeaders` / `XForwardedHeaders` configurables por ambiente, `DefaultHeaders` con `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy`, `Permissions-Policy` y `Cache-Control: no-store`, y `CORS` estricto sin `anyHost()` en `PRODUCTION` exponiendo `X-Request-Id` y `Retry-After`).
  - Perfiles reutilizables en `RateLimiting.kt` (`RateLimitNames.PUBLIC_BOOTSTRAP`, `AUTH_STRICT`, `API_AUTHENTICATED` por `userId` con fallback a IP) aplicados sobre `/v1/bootstrap/config` y excluyendo `/health/live` y `/health/ready`.
  - Suites Kotest `JwtTokenServiceSpec` y `SecurityPluginsSpec` (`testApplication` sin Docker/Postgres) y ampliación de `BootstrapAndHealthRoutesSpec`.

### Changed
- `Security.kt` (`auth-jwt`) valida `sub`, `jti`, `aud` y `typ == "access"`, construye `AuthenticatedUserPrincipal(userId, tokenId)` y responde `401` usando el envelope JSON uniforme de `AppError`.
- `StatusPages.kt` cubre exhaustivamente `BackendDomainException`, `SerializationException`/`BadRequestException`/`ContentTransformationException` (`400`), `ExposedSQLException`/`SQLException` (`500` con log estructurado y cero fuga de tablas/columnas/SQL), `Throwable` (`500`) y códigos `401`, `403`, `404`, `405`, `429` (garantizando `Retry-After`) con `requestId`.
- `Application.kt` instala los plugins en orden seguro (`CallId` -> `CallLogging` -> `ForwardedHeaders` -> `DefaultHeaders` -> `CORS` -> `ContentNegotiation` -> `StatusPages` -> `RateLimit` -> `Authentication` -> `SSE` -> `Routing`).

## [0.3.0] - 2026-12-24

### Added
- **Fase 2.1 (Esquema SQL `V2` Dual Normalizado 3NF/BCNF y Tablas Exposed `1.6.2`):**
  - Documentación oficial de mapeo Fases ↔ Versiones en `docs/ROADMAP_AND_VERSIONING.md` (enlazada en `README.md`) y ampliación de `docs/adr/ADR-001-dual-database-turso-postgres.md` con reglas anti-inyección SQL (DSL tipado de Exposed `1.6.2`, cero interpolación) y normalización 3NF/BCNF.
  - Migraciones Flyway duales `V2__init_domain_schema.sql` para `sqlite` (Turso/SQLite) y `postgresql` con 6 tablas Zero-Knowledge (`rooms`, `room_members`, `room_invites`, `cards`, `timeline_events`, `settlements`), `ON DELETE RESTRICT` global, Foreign Keys compuestas anti-IDOR hacia `room_members(room_id, user_id)`, índices de consulta frecuentes e invariantes `CHECK` numéricos/relacionales portables.
  - Tablas Exposed DSL `1.6.2` (`RoomsTable`, `RoomMembersTable`, `RoomInvitesTable`, `CardsTable`, `TimelineEventsTable`, `SettlementsTable`) en `infrastructure/db/tables/`, manteniendo `:contracts` 100% libre de Exposed.
  - Suite Kotest real `DomainSchemaMigrationSpec` sobre SQLite/Turso verificando migración `V1 -> V2`, `PRAGMA foreign_keys=1`, FKs simples y compuestas anti-IDOR, borrado lógico con cooldown, `ON DELETE RESTRICT`, unicidad de `token_hash`, persistencia opaca de `encrypted_envelope` e invariantes `CHECK`.

## [0.2.4] - 2026-12-24

### Added
- **Fase 1.3 (Persistencia Dual Turso/SQLite + PostgreSQL vía Exposed 1.6.2 JDBC y Bootstrap):**
  - Dependencia `org.xerial:sqlite-jdbc:3.49.1.0` en el módulo principal (manteniendo `:contracts` 100% puro).
  - `DefaultFlywayMigrationRunner` seleccionando migraciones por motor (`db/migration/sqlite/` y `db/migration/postgresql/`).
  - `DefaultTursoDatabaseProvider` (`DatabaseProvider` + `TransactionRunner`) con HikariCP acotado y PRAGMAs configurables (`WAL`, `foreign_keys=ON`, `busy_timeout`).
  - Endpoint `GET /v1/bootstrap/config` (`BootstrapRoutes.kt` / `ApiRoutes.BOOTSTRAP_CONFIG`) sirviendo `BootstrapConfigDto` con `FeatureFlagProvider.toCoreFeatureFlagsConfig()` y cuotas activas.
  - Suites Kotest reales: `TursoDatabaseProviderSpec` (Flyway SQLite + Exposed 1.6.2 + PRAGMAs + `TransactionRunner`) y `BootstrapAndHealthRoutesSpec` (`testApplication` sobre Turso/SQLite real + `/health/live`, `/health/ready`, `/v1/bootstrap/config`).

## [0.2.3] - 2026-12-24

### Added
- **Fase 1.2 (Anillo 1 + Anillo 2 en `:contracts` alineado con `com.miscompras.core` `0.2.3`):**
  - Puertos de Anillo 1: `DatabaseProvider` (`engine: DatabaseEngine`), `MigrationRunner` y `HealthCheckPort` (`AggregatedHealthReport`).
  - Contratos de repositorio Zero-Knowledge de Anillo 2: `RoomRepository`, `CardRepository`, `MemberRepository`, `InviteRepository`, `TimelineRepository` (consumiendo `SequencePageRequest` y `SequencePageResult<T>` de `core 0.2.3` + `requireWithin(PaginationLimitsConfig)`), `SettlementRepository` e `IdempotencyStore` (`IdempotencyRecord`, `IdempotencyCheckResult`).
  - Adaptadores seguros controlados por Feature Flags en el módulo principal: `DefaultNoOpCacheStore` (`CACHE_ENABLED`), `DefaultNoOpRoomEventBroadcaster` (`SSE_REALTIME_ENABLED`) y `DefaultHealthCheckPort`.
  - Suites Kotest TCK (`Ring1AndRing2ContractsSpec`) y verificación del grafo Koin (`KoinModulesVerificationSpec`).

## [0.2.2] - 2026-12-24

### Added
- **Fase 1.1 (Anillo 0 en `:contracts`):**
  - `ConfigSource` y `DefaultHierarchicalConfigSource` con precedencia estricta `.properties` → `.env`/OS env → defaults (cero hardcoding rígido).
  - `BackendFeatureFlag`, `FeatureFlagProvider` y `DefaultFeatureFlagProvider` para comportamientos estándar (`RATE_LIMITING_ENABLED`, `CACHE_ENABLED`, `SSE_REALTIME_ENABLED`, `READ_REPLICA_ROUTING_ENABLED`, `TURSO_EMBEDDED_REPLICA_ENABLED`, `E2EE_STRICT_AAD_REQUIRED`, `CLIENT_ATTESTATION_ENFORCED`, `CLOUD_MEDIA_BACKUP_ENABLED`, `KEY_ROTATION_ON_EPHEMERAL_EXPIRY`) con puente hacia `FeatureFlagsConfig` del core.
  - `DatabaseEngine` (`TURSO_LIBSQL`, `POSTGRESQL`), parámetros configurables de pool/PRAGMA en `DatabaseEngineConfig.Turso`, `ServerConfig`, `PaginationLimitsConfig` y `VersionInfo`.
  - Taxonomía sellada `AppError`, `ValidationResult` / `ValidationViolation`, `ZeroKnowledgeGuard` (`StandardZeroKnowledgeGuard`) y `LifecyclePolicyValidator` (`StandardLifecyclePolicyValidator`).
  - `DefaultClockProvider` y `DefaultIdGenerator` en el módulo principal.
- Enlace completo en `di/SharedCoreModule.kt` de `EnvelopeValidator` (`DefaultEnvelopeValidator` con `EnvelopePolicyConfig` inyectado) y las 13 políticas `Default*` de `com.miscompras.core:shared-domain`.
- Suites Kotest exigentes para Anillo 0 (`Ring0ContractsSpec`) y configuración jerárquica / feature flags (`HierarchicalConfigAndFlagsSpec`).

### Changed
- `StatusPages.kt` migrado a los nuevos códigos canónicos de `ApiErrorCode` (`INVALID_PAYLOAD`, `FORBIDDEN`, `RATE_LIMIT_EXCEEDED`, `INTERNAL_ERROR`) vía `AppError`.
- `DefaultEnvConfigLoader` soporta carga jerárquica completa de `EnvelopePolicyConfig`, `PaginationLimitsConfig`, `BackendFeatureFlag` (y flags custom `feature.custom.*` / `FEATURE_CUSTOM_*`), `DatabaseEngine` y `CacheEngineConfig`.

## [0.2.1] - 2026-12-23

### Added
- Submódulo Gradle independiente `:contracts` (`com.miscompras.backend.contracts.*`) con cero dependencias de infraestructura (sin Exposed, JDBC, Turso/SQLite, Postgres, Lettuce/Redis, Ktor, Koin ni Auth0 JWT).
- Contratos puros organizados por capacidad:
  - `common`: `BackendDomainException`, `ContractResult`, `InfrastructureError`, `ClockProvider`, `IdGenerator`.
  - `health`: `HealthCheckable`, `HealthStatus`, `ComponentHealth`.
  - `config`: `AppEnvironment`, `DatabaseEngineConfig` (`Turso` y `Postgres`), `CacheEngineConfig` (`Redis` e `InMemory`), `JwtConfig`, `CorsConfig`, `RateLimitConfig`, `AppConfig`, `ConfigValidationException`, `EnvConfigLoader`.
  - `persistence`: `DatabaseLifecycle`, `MigrationReport`, `TransactionRunner`, `TransactionScope`, `TransactionMode` (`ReadWrite` y `ReadOnlyReplica`), `TransactionIsolation`.
  - `cache`: `CacheStore`, `CacheEntryOptions`.
  - `realtime`: `RoomEventBroadcaster`, `BroadcastChannel`.
  - `security`: `TokenService`, `AuthenticatedPrincipalPayload`, `TokenVerificationResult`.
- Documentación normativa `contracts/README.md` y suite de tests unitarios Kotest en `:contracts`.

### Changed
- El módulo principal (`miscompras-backend-srv`) consume `project(":contracts")` y adapta `DefaultDatabaseFactory`, `DefaultRedisCacheStore`, `DefaultRedisRoomEventBroadcaster`, `DefaultJwtTokenService`, `DefaultEnvConfigLoader`, Koin, plugins y rutas a los nuevos contratos puros.
- `DefaultEnvConfigLoader` soporta configuración fail-fast tanto para `DB_ENGINE=turso` como `DB_ENGINE=postgres`.

## [0.2.0] - 2026-12-23

### Added
- Propiedad DSL `coreVersion: Property<String>` en `miscomprasCore` (`com.miscompras.core.consumer`) con jerarquía estricta de 3 niveles:
  1. Nivel 1: `miscomprasCore.coreVersion` en `build.gradle.kts`.
  2. Nivel 2: `core.version` (`gradle.properties` / `-Pcore.version`) -> `CORE_VERSION` (env).
  3. Nivel 3 (fallback): `miscompras-core` en `gradle/libs.versions.toml`.
- Bloque `miscomprasCore { }` visible y documentado en el `build.gradle.kts` raíz.
- Documentación versionada por fases en `docs/BUILD_AND_PLUGIN_PHASES.md`, enlazada desde `README.md`.

### Changed
- Migrados los imports de persistencia de Exposed `0.6.x` (`org.jetbrains.exposed.sql.*`) a Exposed `1.6.2` (`org.jetbrains.exposed.v1.jdbc.*`).
- Eliminado `ktorLibs.server.netty` de `build.gradle.kts`, manteniendo únicamente `ktorLibs.server.cio` como motor Ktor.
- Añadido `io.netty:netty-bom:4.2.22.Final` (`implementation(platform(libs.netty.bom))`) para alinear todos los módulos transitivos de Netty usados por `lettuce-core`.
- Actualizado `ktlint-plugin` de `12.2.0` a `15.0.1`, eliminando el warning de deprecación `Configuration.setVisible(boolean)` en Gradle `9.8.1`.

## [0.1.1] - 2026-12-23

### Added
- Composite build `build-logic/` con los plugins Gradle reutilizables `com.miscompras.core.repositories` (`Plugin<Settings>`) y `com.miscompras.core.consumer` (`Plugin<Project>`) compatibles con Gradle `9.8.1`, Kotlin `2.5.0` y Configuration Cache.
- Soporte de override de versión de `com.miscompras.core` vía `-Pcore.version` / `CORE_VERSION` (fallback a `miscompras-core` en `gradle/libs.versions.toml`) y soporte `-PuseLocalCore=true` / `-PlocalCorePath`.

### Changed
- Refactorizados `settings.gradle.kts` y `build.gradle.kts` para consumir `com.miscompras.core.repositories` y `com.miscompras.core.consumer`.
- Actualizado `Dockerfile` para construir con `./gradlew installDist` pasando `GPR_OWNER`, `GPR_USER`, `GPR_KEY` y `CORE_VERSION` únicamente de forma inline en `RUN` de la etapa `builder` (sin `ENV` ni exposición en `runtime`).
- Actualizados `README.md` y `DEPLOYMENT.md` con guía de uso de los plugins `build-logic`, overrides de versión y desarrollo local.

## [0.1.0] - 2026-12-23

### Added
- Documentación normativa y operativa inicial: `GEMINI.md`, `ARCHITECTURE.md`, `DEPLOYMENT.md`, `TESTING.md`, `CHANGELOG.md`, `.env.example` y `README.md`.
- Configuración base de Gradle `9.8.1`, Kotlin `2.5.0`, Java `21`, `ktorLibs` (Ktor 3.x CIO) y catálogo `gradle/libs.versions.toml` con BOMs (Koin, Exposed, Testcontainers, Kotest), ktlint, Kover (`>= 80%`) y soporte de `miscompras-shared-core` vía GitHub Packages o `-PuseLocalCore=true`.
- Arquitectura SOLID/DIP base:
  - `EnvConfigLoader` / `DefaultEnvConfigLoader` con validación fail-fast al arranque.
  - Composition Root en Koin (`configModule`, `sharedCoreModule`, `databaseModule`, `redisModule`, `securityModule`).
  - Plugins modulares de Ktor: `Serialization`, `Logging` (`CallId` + `CallLogging`), `Cors`, `RateLimiting` (`ForwardedHeaders`, `DefaultHeaders`, buckets `default`/`auth`/`mutations`), `StatusPages`, `Security` (`auth-jwt` + `TokenService`) y `Sse` (`RoomEventBroadcaster`).
  - Infraestructura de persistencia y caché: `DatabaseFactory` / `DefaultDatabaseFactory` (HikariCP + Flyway + Exposed + `V1__init_health_check.sql`) y `CacheStore` / `DefaultRedisCacheStore` (Lettuce).
  - Rutas de infraestructura: `/health/live`, `/health/ready`, `/api/v1/system/ping` y `/api/v1/system/sse-ping`.
- Configuración de logging con Logback + Logstash encoder (texto en `local`, JSON estructurado en `staging`/`production`).
- Infraestructura de contenedores y CI/CD: `Dockerfile` multi-etapa, `.dockerignore`, `compose.yml` y workflows de GitHub Actions (`auto-pr-to-develop`, `promote-to-staging`, `promote-to-master`, `ci`, `prepare-release-tag`, `auto-tag-on-merge`, `.github/release.yml`).
