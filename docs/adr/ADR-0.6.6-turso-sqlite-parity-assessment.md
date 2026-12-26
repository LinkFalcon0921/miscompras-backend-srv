# ADR-0.6.6: Evaluación de Paridad, Brechas SQL y Riesgo de Turso / SQLite (`TURSO_LIBSQL`)

- **Estado:** Propuesto / Decisión de compuerta Go/No-Go (`0.6.6`)
- **Fecha:** 2026-12-25
- **Alcance:** Auditoría técnica verificada contra el código fuente actual de `miscompras-backend-srv` (`0.6.5` / `com.miscompras.core:0.6.1`). Sin cambios de código de producción ni migraciones.
- **Relacionado con:** [`ADR-001-dual-database-turso-postgres.md`](ADR-001-dual-database-turso-postgres.md), [`docs/ROADMAP_AND_VERSIONING.md`](../ROADMAP_AND_VERSIONING.md)

---

## 1. Contexto y Objetivo de la Auditoría

`ADR-001` definió una estrategia dual (`TURSO_LIBSQL` para Dev/QA/Staging y `POSTGRESQL` para Producción) detrás de los puertos puros de `:contracts`. Tras completar la Fase 3.3 (`0.6.0`–`0.6.5`: 25 endpoints REST, idempotencia, Valkey, Rauthy JWKS, Supabase Pooler `:5432`/`:6543` y Chain of Responsibility de errores), este ADR audita el estado real de `TURSO_LIBSQL` en el repositorio para decidir si conviene invertir en paridad completa con Turso remoto ahora (`0.6.x`), pausarlo como experimental manteniendo producción/staging en PostgreSQL, o deprecarlo.

Archivos inspeccionados:
- Migraciones Flyway: `src/main/resources/db/migration/postgresql/V1..V2` y `src/main/resources/db/migration/sqlite/V1..V2`.
- Proveedores de BD: `DefaultDatabaseFactory.kt`, `DefaultTursoDatabaseProvider.kt`, `DefaultFlywayMigrationRunner.kt`.
- Traducción de errores SQL: `SqlExceptionMapper.kt`, `errors/ErrorHandlers.kt` (`SqlPersistenceErrorHandler`).
- Repositorios Exposed: `DefaultRoomRepository`, `DefaultMemberRepository`, `DefaultInviteRepository`, `DefaultCardRepository`, `DefaultTimelineRepository`, `DefaultSettlementRepository`.
- Configuración y catálogo: `ConfigContracts.kt`, `DefaultEnvConfigLoader.kt`, `gradle/libs.versions.toml`, `src/integrationTest/kotlin/*`.

---

## 2. Matriz de Hallazgos Verificados

| # | Área | Severidad | Archivo(s) afectado(s) | Hallazgo / Riesgo concreto | Esfuerzo estimado |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **F1** | **Driver remoto libSQL ausente** | **Crítica** | `DefaultTursoDatabaseProvider.kt`, `DefaultEnvConfigLoader.kt`, `gradle/libs.versions.toml` | `DefaultEnvConfigLoader` acepta `libsql://` y `jdbc:libsql:`, pero `DefaultTursoDatabaseProvider` hardcodea `driverClassName = "org.sqlite.JDBC"` y no existe driver JDBC libSQL en `libs.versions.toml`. `authToken` y `syncIntervalSeconds` se parsean pero **no se usan**. Hoy `TURSO_LIBSQL` solo opera contra SQLite local (`jdbc:sqlite:`), fallando al conectar a Turso remoto. | Alto (1–2 semanas: selección/pruebas de driver JDBC/JNI o embedded replica sync) |
| **F2** | **Concurrencia y escalado horizontal** | **Alta** | `DefaultTursoDatabaseProvider.kt`, `DefaultRoomRepository.kt`, `DefaultInviteRepository.kt` | `DefaultTursoDatabaseProvider` usa `maximumPoolSize = 1` y `TRANSACTION_SERIALIZABLE`, serializando todas las lecturas y escrituras por una sola conexión. Subir el pool en SQLite dispara contención `SQLITE_BUSY`/`SQLITE_LOCKED` (bloqueo a nivel de BD). Además, un archivo SQLite local impide múltiples réplicas stateless del BFF en Dokploy. | Alto (requiere libSQL remoto o arquitectura single-writer dedicada) |
| **F3** | **Flyway sobre libSQL remoto y doble DDL** | **Media** | `db/migration/sqlite/V1..V2`, `db/migration/postgresql/V1..V2`, `DefaultFlywayMigrationRunner.kt` | `V1` ya diverge en sintaxis (`ON CONFLICT DO NOTHING` / `EXTRACT(EPOCH...)` vs `INSERT OR IGNORE` / `strftime`) y `V2` en booleanos (`BOOLEAN` vs `INTEGER`). Flyway `13.15.0` soporta `jdbc:sqlite:` pero **no soporta nativamente `jdbc:libsql:`**. Cada nueva migración (`V3+` en `0.7.x`) duplica costo de escritura y mantenimiento. | Medio (costo recurrente por cada migración + adaptador Flyway si se usa `jdbc:libsql:`) |
| **F4** | **ReadOnlyReplica e Isolation ignorados** | **Media** | `DefaultTursoDatabaseProvider.kt` | `execute(...)` fuerza `Connection.TRANSACTION_SERIALIZABLE` y `readOnly = false` incluso para `TransactionMode.ReadOnlyReplica` (por limitación de `sqlite-jdbc`), y `readReplicaUrls` no se enruta. En PostgreSQL (`DefaultDatabaseFactory.kt`), `READ_COMMITTED`, `readOnly = true` y `FLYWAY_DATABASE_URL` están plenamente operativos. | Bajo–Medio (solo relevante si se adopta Turso remoto con réplicas) |
| **F5** | **Cobertura de CI desbalanceada** | **Media** | `src/integrationTest/kotlin/*`, `.github/workflows/ci.yml` | La suite `integrationTest` (Testcontainers `2.0.5`) valida PostgreSQL 17 + Valkey 9.2.2 + `prepareThreshold=0`, pero no existe contenedor `sqld`/`libsql-server` en CI. Sin pruebas contra un servidor libSQL real, cualquier cambio futuro en SQL/Flyway podría romper Turso silenciosamente. | Medio (nuevo contenedor `sqld` + suite paralela en CI) |
| **F6** | **Portabilidad de repositorios Exposed y manejo de errores** | **Baja (Positivo)** | `infrastructure/db/repositories/*.kt`, `SqlExceptionMapper.kt`, `ErrorHandlers.kt` | **Sin brechas críticas:** los 6 repositorios usan 100% Exposed DSL tipado sin `forUpdate()`, sin `ON CONFLICT`, sin `exec(...)` raw ni tipos exclusivos de PostgreSQL (`JSONB`/`UUID`/`TIMESTAMPTZ`). `SqlExceptionMapper` ya traduce `SQLITE_BUSY`/`SQLITE_LOCKED` (`5`, `6`, `517`) a `503 SERVICE_UNAVAILABLE` (`retryable = true`) y `SqlPersistenceErrorHandler` lo expone como `StandardErrorResponse(category = DEPENDENCY)`. | Nulo (ya cubierto) |

---

## 3. Análisis de Opciones

### Opción A — Paridad completa de Turso remoto (`libsql://`) en `0.6.x`
- **Qué implica:** Integrar un driver JDBC/JNI de libSQL (o daemon de Embedded Replica), validar compatibilidad de `DatabaseMetaData` con Exposed `1.6.2` y Flyway `13.15.0`, añadir `sqld` en Testcontainers/CI y soportar `TURSO_AUTH_TOKEN` + `syncIntervalSeconds`.
- **Pros:** Cumple 100% la visión original de `ADR-001` para Staging/QA remoto en Turso.
- **Contras:** Desvía 1–2 semanas antes de `0.6.7` (hardening Docker Hub) y `0.7.x` (funcionalidades de dominio), introduce riesgo de dependencias nativas/JNI en imagen Docker slim y duplica tiempo de CI sin beneficio inmediato (Staging y Producción ya pueden operar sobre PostgreSQL/Supabase con `FLYWAY_DATABASE_URL` y `prepareThreshold=0`).

### Opción B — Mantener `TURSO_LIBSQL` como SQLite local (tests/dev) y pausar Turso remoto hasta `0.7.x` *(Recomendada)*
- **Qué implica:**
  - Operar **PostgreSQL-only** (PostgreSQL 17 local / Supabase Pooler `:5432`/`:6543`) para **Staging y Producción** durante `0.6.x`.
  - Mantener `DefaultTursoDatabaseProvider` (`org.xerial:sqlite-jdbc`) exclusivamente para **desarrollo local sin Docker** y la **suite ultrarrápida de tests unitarios/rutas** (`76` tests en `~2 s` sin Testcontainers).
  - Declarar explícitamente Turso remoto (`libsql://` / `jdbc:libsql:`) como **experimental / pausado** hasta la compuerta de `0.7.x`.
- **Pros:** Cero costo de mantenimiento adicional en `0.6.x`, conserva la velocidad de feedback de tests locales sobre SQLite real, mantiene intacta la arquitectura hexagonal de `ADR-001` y evita reescribir o romper contratos.
- **Contras:** No habilita Turso cloud en Staging todavía; las migraciones `V3+` en `0.7.x` seguirán requiriendo espejo SQLite solo si se mantiene la suite local sobre SQLite.

### Opción C — Deprecar y eliminar `TURSO_LIBSQL` del BFF
- **Qué implica:** Retirar `DatabaseEngine.TURSO_LIBSQL`, `DefaultTursoDatabaseProvider`, `sqlite-jdbc` y `db/migration/sqlite/`, migrando los tests locales de rutas/repositorios a Testcontainers PostgreSQL o H2.
- **Pros:** Un solo juego de migraciones SQL y un único dialecto PostgreSQL.
- **Contras:** Penaliza drásticamente la velocidad y portabilidad de `./gradlew test` (exigiría Docker para tests rápidos o introduciría H2 con falsos positivos de dialecto) y descarta el trabajo ya estable de `V1`/`V2` SQLite sin urgencia real.

---

## 4. Recomendación y Compuerta Go/No-Go

**Decisión recomendada: Opción B (PostgreSQL-only en Staging/Producción; `TURSO_LIBSQL` acotado a SQLite local para dev/tests y Turso remoto pausado hasta `0.7.x`).**

### Compuerta Go/No-Go para reactivar Turso remoto en `0.7.x`
No invertir en implementación de Turso remoto (`libsql://` / Embedded Replica) hasta que se cumplan **todos** los criterios siguientes:
1. **Justificación de costo/negocio verificada:** el costo de instancias PostgreSQL/Supabase en Dev/QA/Staging supera el umbral definido frente a Turso cloud.
2. **Spike técnico de compatibilidad aprobado (timebox <= 1 día):** prueba de concepto pasando `V1`–`V{N}` con Flyway + Exposed `1.6.2` + `DatabaseMetaData` sobre `sqld` real en Docker, sin romper imagen `runtime` no-root (`< 150 MB RAM`).
3. **Paridad de concurrencia documentada:** validación bajo carga concurrente de `incrementAndGetSequence` y `redeemInvite` con tasa de error `SQLITE_BUSY` aceptable o estrategia de reintento explícita.
4. **Cobertura de CI garantizada:** contenedor `sqld` integrado en `.github/workflows/ci.yml` ejecutando la misma suite de regresión que PostgreSQL 17.
