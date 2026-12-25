# Fase 1 — Arquitectura Base, Componentes No Funcionales y Contratos (`miscompras-backend-srv`)

Este documento define la arquitectura objetivo, el catálogo de contratos organizados por anillos de acoplamiento, el mapa de integración con `com.miscompras.core` (preparado para **v2.1**), la matriz de pruebas unitarias iniciales (**Kotest**) y el plan escalonado de implementación (**Fases 1.1, 1.2 y 1.3**).

> **Estado:** Documento de diseño para revisión y aprobación (Fase 1A). No incluye código fuente de producción ni cambios en `build.gradle.kts`, `gradle/libs.versions.toml` ni `gradle.properties`.
>
> **Base actual (`v0.2.1`):** Kotlin `2.5.0`, Java `21`, Gradle `9.8.1`, Ktor `3.6.3` (**CIO**), Koin `4.2.2`, Exposed `1.6.2`, HikariCP `7.1.0`, PostgreSQL JDBC `42.7.15`, Flyway `13.15.0`, Lettuce `7.9.0.RELEASE` + Netty BOM `4.2.22.Final`, Kotest `6.3.0`, MockK `1.14.13`, Kover `0.9.11` (`>= 80%`), ktlint `15.0.1` y submódulo puro `:contracts`.

---

## 1. Principios Rectores de la Fase 1

1. **Construcción por anillos (de menor a mayor dependencia):** primero contratos y lógica pura sin I/O (Anillo 0), luego puertos de infraestructura sin implementaciones (Anillo 1), luego contratos de dominio/repositorios enlazados con `com.miscompras.core` (Anillo 2), y finalmente los adaptadores concretos.
2. **Inversión de Dependencias (DIP) y Segregación de Interfaces (ISP):** todo puerto se declara en `:contracts` sin importar librerías de infraestructura (Exposed, JDBC, SQLite/libSQL, PostgreSQL, HikariCP, Flyway, Lettuce, Ktor, Koin ni Auth0 JWT). Las implementaciones `Default*` viven en el módulo principal y se enlazan exclusivamente en Koin (`di/`).
3. **Cero `object` singletons mutables:** prohibidos para estado compartido o servicios (regla 1.2 de `GEMINI.md`). Solo se permiten `data object` sin estado en jerarquías selladas, tablas Exposed (`Table`) y `companion object` puros.
4. **Frontera Zero-Knowledge E2EE:** el backend es un relé/almacén ciego para cualquier `EncryptedEnvelope`. Los validadores del Anillo 0 verifican límites de tamaño, estructura externa, algoritmos permitidos y metadatos de control, pero **nunca** descifran ni inspeccionan el contenido en claro.
5. **Estrategia de Base de Datos Dual sin API REST de Turso:** **Turso (libSQL / SQLite)** en `local` / `dev` / `QA` / `staging` y **PostgreSQL** en `production`, ambos conectados vía **Exposed 1.6.2 JDBC** + **Flyway 13.15.0** + **HikariCP 7.1.0** (detalle normativo en [ADR-001](adr/ADR-001-dual-database-turso-postgres.md)).

---

## 2. Árbol de Paquetes Propuesto (Hexagonal sobre Ktor 3.6.3 CIO + Koin 4.2.2)

```text
miscompras-backend-srv/
├── build-logic/                                      # Plugins Gradle com.miscompras.core.{repositories,consumer}
├── contracts/                                        # Submódulo puro (:contracts) — 0 dependencias de I/O
│   ├── README.md                                     # Estatuto normativo de :contracts
│   ├── build.gradle.kts                              # Solo Kotlin + coroutines + datetime + shared-{models,contracts}
│   └── src/
│       ├── main/kotlin/com/miscompras/backend/contracts/
│       │   ├── common/                               # [Anillo 0] Primitivas deterministas, errores y resultados
│       │   │   ├── AppError.kt                       # Jerarquía sellada de errores (Validation, Domain, Security, Infra)
│       │   │   ├── BackendDomainException.kt         # Excepción tipada mapeable a ApiErrorResponse
│       │   │   ├── ClockProvider.kt                  # Puerto determinista de tiempo UTC
│       │   │   ├── ContractResult.kt                 # Outcome sellado Success / Failure
│       │   │   ├── IdGenerator.kt                    # Puerto determinista de IDs (UUIDv4/UUIDv7)
│       │   │   ├── ValidationResult.kt               # Acumulador sellado Valid / Invalid(violations)
│       │   │   └── VersionInfo.kt                    # Metadata inmutable del servicio y core consumido
│       │   ├── config/                               # [Anillo 0] Configuración tipada fail-fast
│       │   │   ├── AppConfig.kt                      # Raíz inmutable de configuración
│       │   │   ├── AppEnvironment.kt                 # LOCAL, DEV, QA, STAGING, PRODUCTION
│       │   │   ├── CacheConfig.kt                    # Sealed: Redis / InMemory
│       │   │   ├── DatabaseConfig.kt                 # DatabaseEngine { TURSO_LIBSQL, POSTGRESQL } + pool/PRAGMA/réplicas
│       │   │   ├── EnvConfigLoader.kt                # Puerto de carga y validación fail-fast
│       │   │   ├── SecurityConfig.kt                 # JWT, CORS, RateLimit, Attestation
│       │   │   └── ServerConfig.kt                   # Host, puerto, logLevel, timeouts
│       │   ├── validation/                           # [Anillo 0] Validadores puros y políticas Zero-Knowledge
│       │   │   ├── ContractValidator.kt              # Interfaz genérica validate(input): ValidationResult
│       │   │   ├── EnvelopePolicyValidator.kt        # Límites de bytes, versión de cifrado, campos no vacíos
│       │   │   ├── LifecyclePolicyValidator.kt       # Invariantes de borrado lógico, cooldowns e inmutabilidad
│       │   │   └── ZeroKnowledgeGuard.kt             # Reglas anti-fuga y sanitización de metadatos
│       │   ├── health/                               # [Anillo 1] Observabilidad y readiness
│       │   │   ├── HealthCheckPort.kt                # Puerto para /health/live y /health/ready
│       │   │   └── HealthModels.kt                   # HealthStatus (Healthy/Degraded/Unhealthy), ComponentHealth
│       │   ├── persistence/                          # [Anillo 1] Puertos de base de datos dual
│       │   │   ├── DatabaseProvider.kt               # Estrategia dual (Turso/Postgres) y ciclo de vida
│       │   │   ├── MigrationRunner.kt                # Ejecución de migraciones Flyway por motor
│       │   │   ├── PersistenceModels.kt              # MigrationReport, TransactionMode, TransactionIsolation
│       │   │   └── TransactionRunner.kt              # Unit-of-Work desacoplado de Exposed
│       │   ├── cache/                                # [Anillo 1] Puerto de caché clave-valor
│       │   │   └── CachePort.kt                      # CachePort / CacheStore + CacheEntryOptions
│       │   ├── realtime/                             # [Anillo 1] Puerto de eventos en tiempo real
│       │   │   └── RealtimePublisherPort.kt          # Publicación/suscripción de RoomEventEnvelope + BroadcastChannel
│       │   ├── security/                             # [Anillo 1] Puerto de autenticación/tokens
│       │   │   └── TokenService.kt                   # Emisión y verificación agnóstica (TokenVerificationResult)
│       │   └── domain/                               # [Anillo 2] Repositorios y políticas de dominio (alineados con Core v2.1)
│       │       ├── RoomRepository.kt                 # [PENDIENTE CORE v2.1] Persistencia Zero-Knowledge de salas
│       │       ├── CardRepository.kt                 # [PENDIENTE CORE v2.1] Tarjetas/ítems cifrados y estados
│       │       ├── MemberRepository.kt               # [PENDIENTE CORE v2.1] Miembros, roles y membresías
│       │       ├── InviteRepository.kt               # [PENDIENTE CORE v2.1] Invitaciones y auditoría
│       │       ├── TimelineRepository.kt             # [PENDIENTE CORE v2.1] Secuencia de eventos/sync cursors
│       │       └── SettlementRepository.kt           # [PENDIENTE CORE v2.1] Liquidaciones cifradas
│       └── test/kotlin/com/miscompras/backend/contracts/
│           ├── ring0/                                # Suites Kotest puras de Anillo 0 (0 I/O)
│           ├── ring1/                                # Suites de contrato reutilizables (TCK) para Anillo 1
│           └── ring2/                                # Suites de invariantes de dominio y alineación Core v2.1
└── src/
    ├── main/
    │   ├── kotlin/com/miscompras/backend/
    │   │   ├── Application.kt                        # Arranque Ktor CIO + composición de plugins y rutas
    │   │   ├── di/                                   # Composition Root de Koin 4.2.2
    │   │   │   ├── ConfigModule.kt                   # EnvConfigLoader, AppConfig, VersionInfo, Clock, IdGenerator
    │   │   │   ├── SharedCoreModule.kt               # ÚNICO lugar con imports de :shared-domain (regla GEMINI.md)
    │   │   │   ├── ValidationModule.kt               # Validadores puros del Anillo 0
    │   │   │   ├── DatabaseModule.kt                 # DatabaseProvider, MigrationRunner, TransactionRunner
    │   │   │   ├── CacheAndRealtimeModule.kt         # CachePort, RealtimePublisherPort (Lettuce / InMemory)
    │   │   │   ├── SecurityModule.kt                 # TokenService + JwtVerifierProvider
    │   │   │   └── KoinConfiguration.kt              # Registro consolidado de módulos
    │   │   ├── infrastructure/                       # Adaptadores concretos Default* (Fase 1.3)
    │   │   │   ├── config/DefaultEnvConfigLoader.kt
    │   │   │   ├── common/DefaultClockProvider.kt & DefaultIdGenerator.kt
    │   │   │   ├── db/
    │   │   │   │   ├── DefaultPostgresDatabaseProvider.kt
    │   │   │   │   ├── DefaultTursoDatabaseProvider.kt
    │   │   │   │   ├── DefaultFlywayMigrationRunner.kt
    │   │   │   │   ├── DefaultExposedTransactionRunner.kt
    │   │   │   │   └── tables/                       # Tablas Exposed DSL 100% portables SQLite/Postgres
    │   │   │   ├── cache/DefaultRedisCachePort.kt
    │   │   │   ├── realtime/DefaultRedisRealtimePublisherPort.kt
    │   │   │   └── security/DefaultJwtTokenService.kt
    │   │   ├── plugins/                              # Plugins modulares Ktor 3.6.3 CIO
    │   │   └── routes/                               # Endpoints HTTP/SSE consumiendo solo puertos
    │   └── resources/
    │       ├── logback.xml
    │       └── db/migration/
    │           ├── sqlite/                           # Migraciones Flyway específicas para Turso / SQLite
    │           └── postgresql/                       # Migraciones Flyway específicas para PostgreSQL
    ├── test/kotlin/...                               # Tests unitarios + Ktor testApplication + Koin verify()
    └── integrationTest/kotlin/...                    # Tests Testcontainers (PostgreSQL + Redis) y SQLite embebido
```

```mermaid
flowchart TB
    subgraph Ring0["Anillo 0 — Puro (0 I/O)"]
        R0Config["Config tipada & VersionInfo"]
        R0Prim["ClockProvider & IdGenerator"]
        R0Err["AppError, ContractResult & ValidationResult"]
        R0Val["Validadores E2EE & Ciclo de Vida"]
    end

    subgraph Ring1["Anillo 1 — Puertos de Infraestructura"]
        R1DB["DatabaseProvider, MigrationRunner, TransactionRunner"]
        R1Health["HealthCheckPort"]
        R1Cache["CachePort & RealtimePublisherPort"]
        R1Sec["TokenService"]
    end

    subgraph Ring2["Anillo 2 — Contratos de Dominio & Core v2.1"]
        R2Core["com.miscompras.core:shared-{models,contracts}"]
        R2Repo["Repositorios Zero-Knowledge (Room, Card, Member, Timeline...)"]
    end

    subgraph Adapters["Módulo Principal — Adaptadores Default* (Fase 1.3)"]
        AdTurso["Turso / libSQL JDBC + Exposed + Flyway sqlite"]
        AdPg["PostgreSQL JDBC + HikariCP + Exposed + Flyway postgresql"]
        AdRedis["Lettuce 7.9.0 Redis Cache & Pub/Sub"]
        AdKtor["Ktor 3.6.3 CIO Plugins & Routes + Koin 4.2.2"]
    end

    Ring1 --> Ring0
    Ring2 --> Ring0
    Ring2 --> R2Core
    Adapters --> Ring1
    Adapters --> Ring2
    Adapters --> Ring0
```

---

## 3. Catálogo de Contratos por Anillo

### 3.1 Anillo 0 — Componentes No Funcionales Puros (`0` dependencias de I/O)

**Dependencias permitidas:** Kotlin stdlib, `kotlin.time.Duration`, `kotlinx-datetime` y `com.miscompras.core:shared-{models,contracts}` (solo tipos de datos/errores compartidos).

| Contrato / Tipo | Paquete (`com.miscompras.backend.contracts.*`) | Responsabilidad exacta | Regla de negocio / Invariante que protege |
| :--- | :--- | :--- | :--- |
| `AppConfig`, `ServerConfig` | `config` | Raíz inmutable de configuración del servicio (puerto `1..65535`, `logLevel`, timeouts, perfil de entorno). | Arranque *fail-fast*: impide iniciar el servidor con configuración incompleta o insegura. |
| `DatabaseConfig`, `DatabaseEngine` | `config` | Enum `DatabaseEngine { TURSO_LIBSQL, POSTGRESQL }` + configuración sellada por motor (URL primaria, réplicas de lectura, `authToken` / `embeddedReplicaPath`, credenciales Postgres, `maxPoolSize`, `busyTimeoutMs`, `enableWal`, `enforceForeignKeys`). | Evita mezclar parámetros incompatibles entre motores y previene `SQLITE_BUSY` en SQLite/Turso o pools sin límite en Postgres. |
| `CacheConfig`, `SecurityConfig` | `config` | Configuración sellada de caché (`Redis` / `InMemory`) y seguridad (`JwtConfig`, `CorsConfig`, `RateLimitConfig`). | Bloquea `JWT_SECRET < 32` chars y bloquea wildcard CORS (`*`) en `PRODUCTION`. |
| `EnvConfigLoader`, `ConfigValidationException` | `config` | Puerto de lectura y validación acumulada de variables de entorno sin exponer valores secretos en el mensaje de error. | Cero fuga de secretos en logs de arranque (`GEMINI.md` §5). |
| `VersionInfo` | `common` | Metadata inmutable (`serviceName`, `serviceVersion`, `coreVersion`, `environment`, `commitSha?`). | Trazabilidad desacoplada entre versión del backend y versión del core (`build-logic`). |
| `ClockProvider` | `common` | Puerto `nowEpochMillis(): Long`, `nowIsoUtc(): String` para inyección determinista de reloj. | Tests 100% deterministas en expiración de tokens, cooldowns y timestamps UTC. |
| `IdGenerator` | `common` | Puerto `nextId(): String` para generación controlada de identificadores. | Eliminación de acoplamiento a `UUID.randomUUID()` en casos de uso y tests. |
| `AppError` (sealed) | `common` | Taxonomía sellada unificada: `Validation`, `Domain`, `Unauthorized`, `Forbidden`, `NotFound`, `Conflict`, `RateLimited`, `Infrastructure`. | Mapeo exhaustivo en `StatusPages` hacia `ApiErrorResponse` sin filtrar excepciones internas. |
| `ValidationResult` (sealed) | `common` | `Valid` vs `Invalid(violations: List<ValidationViolation>)` con composición funcional (`combine`). | Permite acumular todos los errores de un payload en un solo paso sin excepciones como flujo de control. |
| `ContractResult<out T, out E>` | `common` | Resultado explícito `Success(value)` / `Failure(error)` para operaciones de puertos. | Fuerza manejo explícito de fallos de infraestructura y negocio. |
| `EnvelopePolicyValidator` | `validation` | Valida invariantes externas de `EncryptedEnvelope`: tamaño máximo en bytes (`ApiLimits`), campos obligatorios no vacíos, versión de esquema criptográfico soportada. | Protege contra DoS por payloads gigantes (`PAYLOAD_BYTE_LIMIT_EXCEEDED`) y garantiza frontera Zero-Knowledge. |
| `LifecyclePolicyValidator` | `validation` | Valida invariantes puras de borrado lógico (tombstone), cooldown de restauración, inmutabilidad de registros cerrados y reglas de eliminación de sala. | Protege consistencia de ciclo de vida (`CONFLICT_DELETE_WINS`, `RESTORE_COOLDOWN_ACTIVE`, `ROOM_IMMUTABLE_RECORD`). |
| `ZeroKnowledgeGuard` | `validation` | Valida que metadatos/headers y estructuras de auditoría no contengan campos sensibles prohibidos ni texto plano donde se exige cifrado. | Cumplimiento estricto de `GEMINI.md` §2 (cero inspección ni almacenamiento en claro de datos E2EE). |

---

### 3.2 Anillo 1 — Puertos de Infraestructura (Interfaces sin implementación concreta)

**Dependencias permitidas:** únicamente Anillo 0 + `kotlinx-coroutines-core` (`Flow`). **Prohibido:** Exposed, JDBC, SQLite, Postgres, HikariCP, Flyway, Lettuce, Ktor, Auth0.

| Puerto / Contrato | Paquete | Responsabilidad exacta | Regla / Garantía arquitectónica |
| :--- | :--- | :--- | :--- |
| `DatabaseProvider` | `persistence` | Contrato de ciclo de vida del motor activo (`engine: DatabaseEngine`, `init(): MigrationReport`, `isInitialized(): Boolean`, `close()`) que encapsula la estrategia dual Turso vs PostgreSQL. | Oculta completamente `HikariDataSource`, `Database` de Exposed y detalles de driver/PRAGMA al resto de la aplicación. |
| `MigrationRunner` | `persistence` | Ejecuta migraciones versionadas seleccionando la carpeta del motor (`db/migration/sqlite` vs `db/migration/postgresql`) y devuelve `MigrationReport`. | Garantiza que el esquema evoluciona de forma auditable y específica por dialecto SQL. |
| `TransactionRunner` | `persistence` | Ejecuta bloques suspendidos bajo `TransactionMode` (`ReadWrite` / `ReadOnlyReplica`) y `TransactionIsolation` (`DEFAULT`, `READ_COMMITTED`, `REPEATABLE_READ`, `SERIALIZABLE`). | Desacopla casos de uso y repositorios de `transaction { }` de Exposed y prepara enrutamiento a réplicas de lectura. |
| `HealthCheckPort` / `HealthCheckable` | `health` | Agrega y consulta `ComponentHealth` (`Healthy`, `Degraded`, `Unhealthy`, `latencyMs`) para `/health/live` y `/health/ready`. | Uniformidad de observabilidad sin acoplar rutas HTTP a nombres de vendors (`postgres`/`redis`). |
| `CachePort` (`CacheStore`) | `cache` | Operaciones clave-valor `get`, `set(ttl / CacheEntryOptions)`, `delete`, `ping` con verificación de TTL positivo. | Permite alternar entre Lettuce/Redis en staging/prod e `InMemory` en local/tests. |
| `RealtimePublisherPort` (`RoomEventBroadcaster`) | `realtime` | Publicación (`publish`) y suscripción reactiva (`subscribe(): Flow<RoomEventEnvelope>`) con `BroadcastChannel` tipado (`Room(roomId)`, `System`). | Desacopla Ktor SSE del broker de mensajería (Redis Pub/Sub u otro en el futuro). |
| `TokenService` | `security` | Emisión (`generateToken`) y verificación (`verifyToken(): TokenVerificationResult` → `Valid` / `Expired` / `Invalid`). | Mantiene `:contracts` libre de Auth0 JWT; el puente `JwtVerifierProvider` vive solo en el módulo Ktor. |

---

### 3.3 Anillo 2 — Contratos de Dominio y Alineación con `com.miscompras.core` (preparado para v2.1)

**Dependencias permitidas:** Anillo 0 + Anillo 1 + `com.miscompras.core:shared-models` + `com.miscompras.core:shared-contracts`. (`:shared-domain` sigue restringido **únicamente** a `di/SharedCoreModule.kt`).

| Contrato de Dominio (Fase 1.2 / post-v2.1) | Responsabilidad | Vínculo con `com.miscompras.core` |
| :--- | :--- | :--- |
| `RoomRepository` | CRUD Zero-Knowledge de salas, estados (`RoomState`), modo de ciclo de vida y transferencia de propiedad. | `RoomSummaryDto`, `RoomState`, `RoomLifecycleMode`, `EncryptedEnvelope` — **[PENDIENTE CORE v2.1]** |
| `CardRepository` | Persistencia de tarjetas cifradas (`EncryptedEnvelope`), transiciones de estado y borrado lógico/restauración. | `CardDto`, `CardState`, `EncryptedEnvelope` — **[PENDIENTE CORE v2.1]** |
| `MemberRepository` | Gestión de miembros de sala, roles operativos/permisos y expiración de membresía. | `RoomMemberDto`, `RoomPermissionRole`, `LiveOperationalRole`, `MembershipType` — **[PENDIENTE CORE v2.1]** |
| `InviteRepository` | Creación, consumo, revocación y auditoría de tokens de invitación con presets de duración. | `InviteAuditDto`, `InviteDurationPreset` — **[PENDIENTE CORE v2.1]** |
| `TimelineRepository` | Append-only de entradas de línea de tiempo y consulta por cursor/secuencia para resincronización offline. | `TimelineEntryDto`, `RoomEventEnvelope`, `RoomEvent` — **[PENDIENTE CORE v2.1]** |
| `SettlementRepository` | Almacenamiento de balances/liquidaciones cifradas y estados de pago por miembro. | `SettlementBalance`, `MemberPaymentStatus`, `EncryptedEnvelope` — **[PENDIENTE CORE v2.1]** |

---

## 4. Mapa de Relación con `com.miscompras.core` (Preparado para v2.1)

### 4.1 Desacoplamiento de versiones vía `build-logic`
El backend **no** acopla su `version` en `gradle.properties` a la versión del core. Gracias al plugin `com.miscompras.core.consumer` (`build-logic/`), la resolución del core sigue la jerarquía estricta de 3 niveles:

1. **Nivel 1 (DSL en `build.gradle.kts`):** `miscomprasCore { coreVersion.set("2.1.0") }` (override explícito por módulo).
2. **Nivel 2 (Property / Env):** `-Pcore.version=2.1.0`, `core.version` en `gradle.properties` o `CORE_VERSION=2.1.0` en CI/Docker/Dokploy.
3. **Nivel 3 (Catálogo):** `miscompras-core = "0.1.1"` en `gradle/libs.versions.toml` (se actualizará a `2.1.x` cuando `miscompras-shared-core` aterrice en `main`).

Para pruebas locales antes de publicar `v2.1` en GitHub Packages, se utilizará el composite build ya soportado:
```bash
./gradlew check -PuseLocalCore=true -PlocalCorePath=../miscompras-shared-core
```

### 4.2 Matriz de vinculación y marcadores `[PENDIENTE CORE v2.1]`

| Módulo de `com.miscompras.core` | Artefactos actuales (`0.1.1`) | Punto de enganche en Fase 1 | Marcador de validación v2.1 |
| :--- | :--- | :--- | :--- |
| `:shared-models` | `EncryptedEnvelope`, `CardDto`, `CardState`, `RoomSummaryDto`, `RoomState`, `RoomMemberDto`, `TimelineEntryDto`, `SettlementBalance`, `BootstrapConfigDto`, `createCoreJson()` | `:contracts` (Anillo 0 y Anillo 2) + serialización Ktor | **[PENDIENTE CORE v2.1]:** verificar cambios en campos de `EncryptedEnvelope` (versionado de esquema, límites de bytes, metadatos de clave) y nuevos DTOs de v2.1. |
| `:shared-contracts` | `ApiErrorCode`, `ApiErrorResponse`, `ApiHeaders`, `ApiLimits`, `ApiRoutes`, `RoomEvent`, `RoomEventEnvelope`, DTOs `*Request`/`*Response` | `:contracts` (Anillo 0 `AppError` / `EnvelopePolicyValidator`, Anillo 1 `RealtimePublisherPort`) + rutas HTTP/SSE | **[PENDIENTE CORE v2.1]:** validar nuevos códigos en `ApiErrorCode`, constantes en `ApiLimits` y posibles interfaces de políticas/casos de uso introducidas en v2.1. |
| `:shared-domain` | `DefaultAccessPolicy`, `DefaultCardStateMachine`, `DefaultCardValidator`, `DefaultConflictResolver`, `DefaultInvitePolicy`, `DefaultModerationPolicy`, `DefaultOfflineReconciler`, `DefaultRoomMetricsCalculator`, `DefaultRoomStateMachine`, `DefaultSettlementCalculator`, `DefaultTextSanitizer` | **Exclusivamente** `di/SharedCoreModule.kt` (Composition Root de Koin) | **[PENDIENTE CORE v2.1]:** enlazar cada `Default*` contra su interfaz correspondiente en `:shared-contracts` dentro de `SharedCoreModule.kt` y verificar con Koin `verify()`. |

---

## 5. Matriz de Pruebas Unitarias Iniciales (Kotest — 0 Docker, 0 BD, 0 Redis)

Todas las pruebas de Fase 1.1 y 1.2 se ejecutan con **Kotest 6.3.0** (`DescribeSpec`) en milisegundos sin contenedores externos y deben mantener cobertura **Kover >= 80%**.

| Suite Kotest | Anillo | Casos de prueba concretos (Happy Path, Edge Cases y Rechazos) |
| :--- | :---: | :--- |
| `ConfigContractsSpec` | 0 | **Happy:** parseo válido de `AppEnvironment` (case-insensitive y con espacios), construcción de `DatabaseConfig.Turso` (con y sin `embeddedReplicaPath`), `DatabaseConfig.Postgres` (con réplicas de lectura), `CacheConfig.Redis` e `InMemory`.<br>**Rechazos:** `APP_ENV` inválido, `PORT` fuera de `1..65535`, `JWT_SECRET < 32` chars, wildcard `*` en `CORS_ALLOWED_ORIGINS` cuando `APP_ENV=production`, `DATABASE_URL` incompatible con `DB_ENGINE`, acumulación de múltiples errores en `ConfigValidationException` sin incluir el valor de secretos. |
| `SystemPrimitivesAndVersionSpec` | 0 | **Happy:** contrato determinista de `ClockProvider` (instante fijo en tests) e `IdGenerator` (secuencia predecible); inmutabilidad de `VersionInfo`.<br>**Edge:** validación de `VersionInfo` con formatos `MAJOR.MINOR.HOTFIX` válidos vs inválidos. |
| `AppErrorAndValidationResultSpec` | 0 | **Happy:** mapeo exhaustivo de cada subtipo de `AppError` a `ApiErrorCode` + código HTTP; composición de `ValidationResult.Valid` + `Invalid` acumulando todas las violaciones.<br>**Rechazos:** `BackendDomainException` con `httpStatus` fuera de `400..599` o mensaje en blanco. |
| `EnvelopePolicyValidatorSpec` | 0 | **Happy:** `EncryptedEnvelope` dentro de límites de bytes, versión de cifrado soportada y campos requeridos válidos.<br>**Edge:** tamaño exacto en el límite superior permitido (`== maxBytes`).<br>**Rechazos:** `maxBytes + 1` (`PAYLOAD_BYTE_LIMIT_EXCEEDED`), ciphertext/nonce vacío, versión de esquema desconocida. |
| `LifecyclePolicyValidatorSpec` | 0 | **Happy:** borrado lógico válido, restauración después de expirar el cooldown usando `ClockProvider` determinista.<br>**Rechazos:** mutación sobre registro inmutable (`ROOM_IMMUTABLE_RECORD`), intento de restauración durante cooldown activo (`RESTORE_COOLDOWN_ACTIVE`), conflicto delete-wins (`CONFLICT_DELETE_WINS`). |
| `PersistencePortContractSpec` | 1 | **Happy:** verificación de `MigrationReport`, enrutamiento `TransactionMode.ReadWrite` vs `ReadOnlyReplica(allowStaleReads)`, mapeo de `TransactionIsolation`.<br>**Edge:** comportamiento de `TransactionRunner` fake en memoria ante rollback por excepción y re-lanzamiento limpio. |
| `HealthCacheRealtimeSecuritySpec` | 1 | **Happy:** `HealthStatus` (`Healthy`/`Degraded`/`Unhealthy`), `ComponentHealth.isHealthy`, `CacheEntryOptions` con TTL positivo, `BroadcastChannel.Room`/`System`, `TokenVerificationResult` (`Valid`/`Expired`/`Invalid`).<br>**Rechazos:** `CacheEntryOptions` con TTL `<= 0`, `BroadcastChannel.Room` con `roomId` en blanco, `AuthenticatedPrincipalPayload` con `subject` en blanco. |
| `DomainContractAlignmentSpec` | 2 | **Happy / Rechazos:** *[PENDIENTE CORE v2.1]* tests de contrato sobre implementaciones fake/in-memory de `RoomRepository`, `CardRepository` y `TimelineRepository` verificando idempotencia, secuencia monotónica de `sequenceNumber` y frontera Zero-Knowledge. |

---

## 6. Plan de Implementación Escalonado (Fases 1.1, 1.2 y 1.3)

### Fase 1.1 — Anillo 0 (Componentes No Funcionales + Validadores + Tests Unitarios)
- **Alcance:** completar en `:contracts` los tipos faltantes del Anillo 0 (`VersionInfo`, `ServerConfig`, `DatabaseEngine` + parámetros de pool/PRAGMA en `DatabaseConfig`, `AppError`, `ValidationResult`, `EnvelopePolicyValidator`, `LifecyclePolicyValidator`, `ZeroKnowledgeGuard`).
- **Criterio de salida:** `.\gradlew.bat :contracts:ktlintCheck :contracts:test :contracts:koverVerify` en verde con cobertura `>= 80%`, cero dependencias de I/O en `:contracts`.

### Fase 1.2 — Anillo 1 y Anillo 2 (Puertos de Infraestructura Dual + Contratos de Dominio Core v2.1)
- **Alcance:**
  - Refinar puertos de Anillo 1 (`DatabaseProvider`, `MigrationRunner`, `TransactionRunner`, `HealthCheckPort`, `CachePort`, `RealtimePublisherPort`, `TokenService`).
  - Actualizar `miscompras-core` a **v2.1** (cuando esté validada en `main` del core) e incorporar contratos de repositorio de Anillo 2 + bindings en `di/SharedCoreModule.kt`.
  - Crear suites Kotest de contrato (TCK) reutilizables por los adaptadores concretos.
- **Criterio de salida:** `.\gradlew.bat ktlintCheck test koverVerify` en verde y `KoinConfiguration` validado con Koin `verify()`.

### Fase 1.3 — Adaptadores Concretos (Exposed 1.6.2 + Flyway Dual + Turso JDBC + PostgreSQL + Ktor Base)
- **Alcance:**
  - Incorporar dependencias JDBC para SQLite/Turso definidas en [ADR-001](adr/ADR-001-dual-database-turso-postgres.md).
  - Implementar `DefaultTursoDatabaseProvider` (SQLite/libSQL JDBC + `WAL` + `PRAGMA foreign_keys = ON` + `busy_timeout`) y `DefaultPostgresDatabaseProvider` (`pgjdbc` + `HikariCP`).
  - Implementar `DefaultFlywayMigrationRunner` seleccionando `classpath:db/migration/sqlite` o `classpath:db/migration/postgresql`.
  - Implementar `DefaultExposedTransactionRunner`, adaptadores de `ClockProvider`/`IdGenerator` y pruebas de integración reales (SQLite/Turso local + Testcontainers PostgreSQL & Redis).
- **Criterio de salida:** `./gradlew check` (incluyendo `integrationTest`, `ktlintCheck` y `koverVerify >= 80%`) en verde en ambos motores.
