# Changelog

Todos los cambios notables de `miscompras-backend-srv` se documentan en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y el versionado cumple la regla estricta `MAJOR.MINOR.HOTFIX` definida en `GEMINI.md` y sincronizada con `gradle.properties`.

## [Unreleased]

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
- Infraestructura de contenedores y CI/CD: `Dockerfile` multi-etapa, `.dockerignore`, `docker-compose.yml` y workflows de GitHub Actions (`auto-pr-to-develop`, `promote-to-staging`, `promote-to-master`, `ci`, `prepare-release-tag`, `auto-tag-on-merge`, `.github/release.yml`).
