# Roadmap y Versionado Oficial (`miscompras-backend-srv`)

Este documento establece el mapeo oficial entre las **Fases de Desarrollo** del servicio `miscompras-backend-srv` y su versión semántica estricta `MAJOR.MINOR.HOTFIX` en `gradle.properties` y `CHANGELOG.md`.

---

## Regla de Versionado por Fases

- **Fuente única de verdad:** `version=<MAJOR>.<MINOR>.<HOTFIX>` en [`gradle.properties`](../gradle.properties).
- **Incremento por fase mayor:** cada fase mayor incrementa **`MINOR`** (`0.X.0`).
- **Incremento por subfase o parche:** cada subfase o corrección dentro de la fase incrementa **`HOTFIX`** (`0.X.Y`).
- **Release de producción:** la culminación de la Fase 4 promueve a **`1.0.0`** (`v1.0.0`).
- **Sin sufijos `-SNAPSHOT`** en ramas protegidas (`develop`, `staging`, `main`), conforme a [`GEMINI.md`](../GEMINI.md).

---

## Tabla Oficial de Fases ↔ Versiones

| Fase | Subfase | Versión | Alcance principal |
| :--- | :--- | :--- | :--- |
| **Fase 0** | `0.x` | `0.1.x` | Cimientos del proyecto, catálogo de dependencias, plugins `build-logic` y gobernanza Git/CI. |
| **Fase 1** | `1.x` | `0.2.x` | Arquitectura hexagonal, submódulo puro `:contracts` (Anillos 0, 1 y 2), persistencia dual Turso/PostgreSQL (`V1`) y endpoint `/v1/bootstrap/config`. |
| **Fase 2** | `2.1` | `0.3.0` | Esquema SQL `V2` dual (SQLite/Turso + PostgreSQL) normalizado en 3NF/BCNF con FKs compuestas anti-IDOR y tablas Exposed `1.6.2`. |
| **Fase 2** | `2.2` | `0.3.1` | Seguridad Ktor: JWT, `TokenService`, CORS, Rate Limiting y `StatusPages`. |
| **Fase 2** | `2.3` | `0.3.2`–`0.3.4` | Repositorios Exposed y servicios de dominio (Anillo 2). |
| **Fase 3** | `3.1` | `0.4.0` | Estado distribuido con Valkey (caché, idempotencia atómica `SET NX EX`, Pub/Sub dedicado y rate limit por `userId`) + fallback `InMemory`. |
| **Fase 3** | `3.2` | `0.5.0` | Delegación de identidad a Rauthy (OIDC/JWKS dual `HMAC256`/`RS256`) y streaming Ktor SSE Zero-Knowledge (`ApiRoutes.ROOM_STREAM`). |
| **Fase 3** | `3.3` | `0.6.0`–`0.6.4` | API REST Core Zero-Knowledge (25 endpoints), idempotencia HTTP canónica, rate limiting de 3 niveles, integración Testcontainers `2.0.5` (PostgreSQL 17 + Valkey 9.2.2), Docker BuildKit `installDist` en capas, unificación de `DatabaseEngine` (`0.6.2`), logging JSON activable `logback-prod.xml` (`0.6.3`), soporte `FLYWAY_DATABASE_URL` + regresión Rauthy JWKS / Supabase Pooler (`0.6.4`). |
| **Fase 3** | `3.3.5` | `0.6.5` | Adopción de `com.miscompras.core:0.6.1`, Chain of Responsibility centralizada de errores (`StandardErrorResponse` + `ErrorHandlerChainLink` en `StatusPages`) y manejo condicional de desconexión limpia en SSE. |
| **Fase 3** | `3.3.6` | `0.6.6` | Auditoría de paridad y riesgo **Turso / SQLite** ([`ADR-0.6.6`](adr/ADR-0.6.6-turso-sqlite-parity-assessment.md)): **Decisión Opción B** — operar PostgreSQL-only en Staging/Producción, mantener `TURSO_LIBSQL` acotado a SQLite local (dev/tests) y pausar Turso remoto hasta compuerta Go/No-Go en `0.7.x`. |
| **Fase 3** | `3.3.7` | `0.6.7` | **Hardening `installDist` y publicación `linux/amd64` en GHCR (cierre serie `0.6.x`):** BuildKit Secrets sin credenciales en capas, `.dockerignore` estricto, permisos de solo lectura no-root, etiquetas OCI, workflow `.github/workflows/ghcr-publish.yml` con escaneo Trivy pre-push y guía de despliegue Dokploy/Caddy SSE en `DEPLOYMENT.md`. |
| **Fase 4** | `4.1.0` | `0.7.0` | **Adopción de `com.miscompras.core:0.7.0` (Core Feature Flag Contract):** contrato puro KMP (`FlagPlatform`, `FlagEnvironment`, `FlagValue`, `FlagEntry` `Resolved`/`Failed`, `FlagSnapshot`, `FlagEvaluationContext`, `FlagProviderLink`, `FeatureFlagEvaluator`, `ScopedFlagManager`, `FlagAccessError` y `DefaultFlagAccessErrorHandlerLink`). |
| **Fase 4** | `4.1.1` | `0.7.1` | **Deprecación gradual + Environments / Bootstrap Flag Provider (`EnvBootstrapFlagProviderLink`):** paquete interno desacoplado `flags/` sin SDKs externos, `@Deprecated` en `DefaultFeatureFlagProvider` (retiro planificado junto con `FeatureFlagsConfig` en `0.8.x`/`0.9.x` cuando Mobile y BFF consuman exclusivamente `FlagSnapshot`), `EnvEnvironmentKeyMapper` configurable (`DEV`/`STAGING`/`PROD`), claves planas exactas (`wireKey`, ej. `sse_realtime_enabled`) con errores parciales por flag (`FlagEntry.Failed` / `FLAG_TYPE_MISMATCH`), allowlist pública `MOBILE` + resguardo por secreto para `platform=BACKEND`, exclusión estricta de secretos/infra, integración aditiva de `flagSnapshot` en `GET /v1/bootstrap/config`, y mapeo `FlagAccessException` → `StandardErrorResponse` (`401`/`403`/`503`/`504`) en `StatusPages`. |
| **Fase 4** | `4.1.2` | `0.7.2` | **Adopción de `com.miscompras.core:0.7.1` + Runtime Flag Provider Chain (`Unleash` HTTP → `CacheStore` → `EnvBootstrap`) y rotación de secretos backend:** eliminación de duplicados locales (`FlagEnvironmentKeyMapper`, `ScopedFlagManagerFactory`, `FlagValueParser`, `ApiHeaders`/`ApiQueryParams`, `FlagPlatform.fromWireOrNull`), configuración fail-fast `FeatureFlagRuntimeConfig` (`FLAGS_PROVIDER_MODE=env|unleash`), adaptador HTTP cero-SDK `DefaultUnleashHttpFlagClient` + `UnleashFlagProviderLink`, caché resiliente `CachedFlagProviderLink` sobre `CacheStore` (Valkey/InMemory) y verificación multi-token en tiempo constante `BackendBootstrapSecretVerifier` (`BOOTSTRAP_BACKEND_SECRETS`). |
| **Fase 4** | `4.2.0` | `0.7.3` | **Room Snapshot consistente sobre `com.miscompras.core:0.8.0` (`GET /v1/rooms/{roomId}/snapshot`):** coordinador delgado `RoomSnapshotService` / `DefaultRoomSnapshotService` ejecutando una única transacción `REPEATABLE_READ` sobre los 4 repositorios existentes (`RoomRepository`, `MemberRepository`, `CardRepository`, `SettlementRepository`) sin migraciones SQL ni columnas en claro; soporta `?includeDeleted=false|true`, anti-IDOR (`403`), `404` en sala inexistente/soft-deleted y `401` sin JWT. `POST /reconcile` diferido a `0.7.4` por YAGNI. |
| **Fase 4** | `4.2.1` | `0.7.4` | **Proveedor oficial Unleash JVM SDK (`io.getunleash:unleash-client-java:12.3.3`):** reemplazo completo de `DefaultUnleashHttpFlagClient` por `UnleashSdkClient` / `DefaultUnleashSdkClient` (`flags/unleash/`) detrás de `UnleashFlagProviderLink`, variables `UNLEASH_*` (+ `FLAGS_PROVIDER_MODE` conservado para futuros proveedores), arranque no bloqueante (`synchronousFetchOnInitialisation = false`), cierre limpio en `ApplicationStopped`, sanitización estricta de `UnleashContext` y cadena CoR `Unleash → CacheStore → EnvBootstrapFlagProviderLink` (o directo `Unleash → EnvBootstrap` si `FLAGS_CACHE_ENABLED=false`) con short-circuit en `Unauthorized`/`Ineligible`. |
| **Fase 4** | `4.2.2` | `0.7.5` | **Hardening de evaluación dinámica de Feature Flags y simulación de servicios:** evaluación por request en `RateLimiting` (`isEnabled: () -> Boolean` con bypass inmediato) y en `RoomSseRoutes` (`SSE_REALTIME_ENABLED` → `503 SERVICE_UNAVAILABLE` antes de comprometer el stream), verificación en caliente de `StandardZeroKnowledgeGuard` (`E2EE_STRICT_AAD_REQUIRED`), harness reusable `ControllableFlagSimulationHarness` y suites `FlagDynamicSimulationSpec` + `ServiceFlagReactionSpec`. |
| **Fase 4** | `4.2.3` | `0.7.6` | **Hardening asíncrono, concurrencia y cumplimiento SOLID pre-carga:** eliminación de `runBlocking` en `TransactionRunner` (dispatcher acotado `Dispatchers.IO.limitedParallelism(maxPoolSize)` + `MDCContext`, bloque no-`suspend` y repositorios JDBC síncronos), caché L1 no bloqueante (`ConcurrentHashMap` + TTL) + write-behind asíncrono deduped por `revision` y `warmUp` en `DefaultCachedFlagProviderLink`, `AsyncAppender` (`neverBlock=true` en prod + `DefaultShutdownHook` + MDC `requestId`), drenaje ordenado en `ApplicationStopping`/`ApplicationStopped` (SSE acotado, `flushAndClose`, `UnleashSdkClient.start()`/`shutdown()`, fix de `close()` lazy en `DefaultValkeyClientProvider` y `CancellationException`), refactor SOLID (`SqlExceptionMapper`, `DefaultZeroKnowledgeGuard` fuera de `:contracts`, `CacheKeyBuilder` en `:contracts/cache`, `FlagSafetyPolicy`/`FlagRevisionHasher`/`FlagSnapshotCache` y `FlagQualifiers`), `CacheStore.set(options)` con `overwriteExisting=false`, y alineación anti-IDOR `403 → 404` en `DefaultRoomSnapshotService`. |
| **Fase 4** | `4.2.4` | `0.7.7` | **Cierre SOLID `M6`/`M7`/`M8`, límite `≤ 600` líneas y matriz Gradle Local/Docker:** segregación `TokenIssuer`/`TokenVerifier` (`DefaultJwksTokenVerifier`), `HealthCheckPort` en `/health/ready`, `RateLimitProfile` enum, `401` `StandardErrorResponse` en `Security.kt`, `ConfigParsingContext.parseStrictBoolean` (`true`/`false`/`on`/`off`), `VersionInfoFactory` sin excepciones, descomposición modular de `DefaultEnvConfigLoader`, tareas Gradle `testSqliteLocal` y `testDockerEnvMatrix` (`docs/TESTING_AND_ENV_MATRIX.md`). |
| **Fase 4** | `4.2.5` | `0.7.8` | **`M3` (`SafeObjectLogFormatter`), coordinación SSE de edición concurrente y guías JWT segregadas:** redacción CoR+Strategy en `toString()` de `ConfigContracts`/`FeatureFlagRuntimeContracts`, `CardEditLockService` efímero sobre SSE (`card_edit_lock`) con liberación por desconexión/TTL, guías lineales `docs/JWT_MODE_HS256_GUIDE.md` y `docs/JWT_MODE_JWKS_GUIDE.md` + índice `docs/JWT_AUTH_MODES.md`. |
| **Fase 4** | `4.2.6` | `0.7.9` | **Factory JDBC ↔ R2DBC:** abstracción de driver reactivo/no bloqueante manteniendo el esquema Zero-Knowledge. |
| **Fase 4** | `4.3.0` | `0.8.0` | **Sesiones anónimas vinculadas a dispositivo (`/v1/auth/anonymous`, `/refresh`, `/logout`):** contratos segregados (`AnonymousSessionService`, `AuthIdentityPort`, `DeviceBindingStore`), migración Flyway `V3` dual (PostgreSQL/SQLite) con `expires_at` persistido en BD (tope duro 72 h / 3 días, `ANON_ACCOUNT_TTL_HOURS`), feature flag `auth_anonymous_enabled`, rate limit `AUTH_ANONYMOUS` y sanitización de logs/DTOs (`SafeObjectLogFormatter`). |
| **Fase 4** | `4.3.x` | `0.8.x` | Dominio extendido (`Reconcile` offline, `Decision Pings`, `Media`, `Checkout` adicional, `Account`), GrowthBook SDK, compuerta Go/No-Go Turso (`ADR-0.6.6`), retiro de símbolos `@Deprecated` de flags. |
| **Fase 4** | `4.4.0` | `0.9.0` | **Mailpit / Postal + OTP** y observabilidad avanzada antes de `v1.0.0`. |

---

## Referencias

- [`GEMINI.md`](../GEMINI.md) — Estatuto normativo de agentes y arquitectura.
- [`CHANGELOG.md`](../CHANGELOG.md) — Historial detallado de cambios por versión.
- [`docs/BRANCHING_AND_RELEASES.md`](BRANCHING_AND_RELEASES.md) — Flujo de ramas y etiquetado automático.
- [`docs/PHASE_3_STATELESS_BFF_PLAN.md`](PHASE_3_STATELESS_BFF_PLAN.md) — Plan técnico y auditoría *Shared-Core First* de Fase 3 (`0.4.0`–`0.6.0`).
- [`docs/adr/ADR-001-dual-database-turso-postgres.md`](adr/ADR-001-dual-database-turso-postgres.md) — Estrategia de base de datos dual Turso/PostgreSQL.
- [`docs/adr/ADR-002-valkey-stateless-state.md`](adr/ADR-002-valkey-stateless-state.md) — Estado distribuido y Pub/Sub con Valkey para BFF stateless.
- [`docs/adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md`](adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md) — Delegación de identidad a Rauthy (OIDC/JWKS) y borde en Traefik.
- [`docs/adr/ADR-0.6.6-turso-sqlite-parity-assessment.md`](adr/ADR-0.6.6-turso-sqlite-parity-assessment.md) — Evaluación de paridad, brechas SQL y compuerta Go/No-Go para Turso/SQLite (`0.6.6`).
