# ADR-001: Estrategia de Base de Datos Dual — Turso (libSQL vía Exposed JDBC) en Dev/QA/Staging y PostgreSQL en Producción

- **Estado:** Aprobado e implementado (Fase 1.3 / Fase 2.1)
- **Fecha:** 2026-12-23
- **Contexto del proyecto:** `miscompras-backend-srv` (Kotlin `2.5.0`, Java `21`, Ktor `3.6.3` CIO, Exposed `1.6.2`, HikariCP `7.1.0`, Flyway `13.15.0`)

---

## 1. Contexto y Motivación

El servicio backend necesita una base de datos relacional para persistir metadatos de salas, membresías, auditoría de invitaciones, secuencias de sincronización y payloads cifrados opacos (`EncryptedEnvelope`).

- En **Producción**, **PostgreSQL** (con réplicas de lectura, rotación y alta concurrencia de escrituras) es el motor objetivo definitivo.
- En **Desarrollo, QA y Staging**, mantener instancias gestionadas de PostgreSQL eleva innecesariamente los costos operativos para un tráfico bajo y una cadencia rápida de iteración.
- **Turso (libSQL / SQLite)** ofrece un costo mínimo (o gratuito en dev/QA), baja latencia y soporte para réplicas embebidas, manteniendo un modelo relacional SQL compatible con **Exposed 1.6.2**.
- Requisito explícito de arquitectura: **la conexión a Turso debe realizarse a nivel de base de datos vía Exposed JDBC (driver JDBC / conexión SQL directa), NO mediante llamadas HTTP a la API REST de Turso**, para que el código de acceso a datos (Exposed DSL + `TransactionRunner`) sea portátil entre ambos motores sin reescribir repositorios al promover de `staging` a `main`.

---

## 2. Decisión Arquitectónica

Adoptar una **estrategia de persistencia dual detrás de puertos puros en `:contracts`** (`DatabaseProvider`, `MigrationRunner`, `TransactionRunner`, `DatabaseConfig` con `DatabaseEngine { TURSO_LIBSQL, POSTGRESQL }`):

1. **Dev / QA / Staging (`DB_ENGINE=turso`):**
   - Conexión JDBC compatible con SQLite/libSQL gestionada por `DefaultTursoDatabaseProvider` + `HikariDataSource` configurado para concurrencia controlada + **Exposed 1.6.2** (`SQLiteDialect`).
   - Migraciones ejecutadas por **Flyway 13.15.0** desde `classpath:db/migration/sqlite`.
   - Soporte para dos modos operativos transparentes bajo `DatabaseConfig.Turso`:
     - **Modo SQLite local / réplica embebida (`jdbc:sqlite:...`):** archivo local sincronizado con Turso (máxima compatibilidad verificada con `org.xerial:sqlite-jdbc`, Exposed `SQLiteDialect` y Flyway).
     - **Modo libSQL JDBC directo (`jdbc:libsql:...` / `libsql://...`):** conectado mediante driver JDBC libSQL (sujeto a prueba de humo de compatibilidad de `DatabaseMetaData` con Exposed 1.6.2 y Flyway 13.15.0 al iniciar Fase 1.3).
2. **Producción (`DB_ENGINE=postgres`):**
   - Conexión JDBC vía `org.postgresql:postgresql` (`42.7.15`) + `HikariDataSource` multi-conexión + **Exposed 1.6.2** (`PostgreSQLDialect`).
   - Migraciones ejecutadas por **Flyway 13.15.0** desde `classpath:db/migration/postgresql`.
3. **Aislamiento total:** ningún caso de uso, ruta HTTP/SSE ni contrato en `:contracts` puede importar `org.jetbrains.exposed.*`, `java.sql.*`, `com.zaxxer.hikari.*` ni `org.flywaydb.*`.

---

## 3. Análisis Técnico de Compatibilidad (Exposed 1.6.2 + Flyway 13.15.0 + HikariCP 7.1.0)

### 3.1 Dialectos SQL y Tipos de Columna Portables

PostgreSQL soporta tipos y sintaxis que **no existen** en SQLite/libSQL (`JSONB`, `UUID` nativo, `TIMESTAMPTZ`, índices `GIN`, `ON CONFLICT` con cláusulas específicas de Postgres). Dado que el backend es **Zero-Knowledge E2EE** (nunca consulta campos internos de los JSON cifrados), **no necesitamos `JSONB` indexable**.

Regla obligatoria para todas las tablas en Exposed DSL (`infrastructure/db/tables/`):

| Concepto | Tipo en Exposed DSL (portable) | Mapeo SQLite / Turso | Mapeo PostgreSQL | Regla |
| :--- | :--- | :--- | :--- | :--- |
| Identificadores (`id`, `roomId`, `userId`) | `varchar("id", 36)` | `VARCHAR(36)` | `VARCHAR(36)` | Evita incompatibilidad con `UUID` nativo de Postgres. |
| `EncryptedEnvelope` / JSON | `text("envelope_json")` | `TEXT` | `TEXT` | Serializado vía `createCoreJson()`; nunca indexar contenido cifrado. |
| Timestamps UTC | `long("created_at_epoch_ms")` | `BIGINT` / `INTEGER` | `BIGINT` | Ordenable, sin ambigüedad de zona horaria ni `TIMESTAMPTZ`. |
| Booleanos | `bool("is_deleted")` | `INTEGER` (`0`/`1`) | `BOOLEAN` | Exposed traduce automáticamente en ambos dialectos. |
| Contadores / Secuencias | `long("sequence_number")` | `BIGINT` | `BIGINT` | Compatible para cursores de timeline y optimistic locking. |
| Nombres de tabla / columna | `snake_case` minúscula | `snake_case` | `snake_case` | Evita problemas de *case-sensitivity* con identificadores entrecomillados. |

### 3.2 Migraciones Flyway por Motor

- Flyway `13.15.0` no permite ejecutar scripts con DDL exclusivo de PostgreSQL (por ejemplo `TIMESTAMPTZ`, `JSONB`, `SERIAL`) contra SQLite/libSQL.
- **Mitigación:** separar obligatoriamente las rutas de migración:
  - `src/main/resources/db/migration/sqlite/` (DDL compatible con SQLite 3 / libSQL)
  - `src/main/resources/db/migration/postgresql/` (DDL compatible con PostgreSQL 16+)
- `DefaultFlywayMigrationRunner` configurará `.locations("classpath:db/migration/${engineFolder}")` según `DatabaseEngine`.
- Toda nueva tabla o columna deberá incluir su migración espejo (`V{N}__*.sql`) en ambas carpetas y validarse en CI/tests.

### 3.3 Pool HikariCP y Concurrencia (`SQLITE_BUSY`)

| Parámetro | PostgreSQL (Producción) | Turso / SQLite (Dev / QA / Staging) |
| :--- | :--- | :--- |
| `maximumPoolSize` | Configurable (default `10`, escalable `10..20`) | `1` para archivo SQLite/réplica local (o pool acotado `<= 4` si el driver libSQL gestiona concurrencia remota) |
| `isAutoCommit` | `false` | `false` |
| `transactionIsolation` | `TRANSACTION_REPEATABLE_READ` | `TRANSACTION_SERIALIZABLE` (único nivel real de SQLite fuera de `READ_UNCOMMITTED`) |
| `connectionInitSql` | Opcional (`SELECT 1`) | `PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000;` |
| Llaves foráneas | Activas por defecto | **Desactivadas por defecto en SQLite** — obligatorio activar con `PRAGMA foreign_keys=ON` en cada conexión |

### 3.4 Compatibilidad del Driver JDBC para Turso / libSQL con Exposed 1.6.2 y Flyway 13.15.0

Riesgo clave:
- Exposed `1.6.2` selecciona el dialecto inspeccionando `Connection.metaData.databaseProductName` (espera `"SQLite"` para activar `SQLiteDialect`).
- Flyway `13.15.0` selecciona `SQLiteDatabaseType` inspeccionando el prefijo de URL JDBC (`jdbc:sqlite:`) y los metadatos del driver.
- Si un driver JDBC de libSQL remoto reporta un `databaseProductName` distinto de `"SQLite"` o usa un esquema `jdbc:libsql:` no reconocido por Flyway, **Exposed o Flyway fallarán al arrancar** salvo que se registre el dialecto/driver explícitamente.

**Mitigaciones exactas para Fase 1.3:**
1. Incluir `org.xerial:sqlite-jdbc` como driver base verificado para SQLite/réplica embebida local (funciona *out-of-the-box* con Exposed `SQLiteDialect` y Flyway `SQLiteDatabaseType`).
2. Al conectar contra Turso remoto vía libSQL JDBC, ejecutar una **prueba de humo obligatoria en Fase 1.3** validando:
   - Detección de `SQLiteDialect` en Exposed `1.6.2` (o configuración explícita `DatabaseConfig { explicitDialect = SQLiteDialect() }` en `Database.connect(...)`).
   - Compatibilidad de `Flyway.configure()` con la URL y `DataSource` del driver libSQL.
   - Si el driver libSQL JDBC presentara incompatibilidad con Flyway `13.15.0` en `jdbc:libsql:`, utilizar **Turso Embedded Replica** (sincronización local libSQL hacia archivo SQLite consumido vía `jdbc:sqlite:` por HikariCP + Exposed + Flyway) manteniendo 100% SQL nativo sin REST API.

---

## 4. Dependencias Exactas a Agregar o Ajustar en Fase 1.2 / 1.3

> **Nota:** Ninguna de estas dependencias se modifica todavía en Fase 1A; quedan documentadas para aprobación antes de editar `gradle/libs.versions.toml` y `build.gradle.kts`.

| Dependencia | Módulo destino | Propósito | Notas de versión / compatibilidad |
| :--- | :--- | :--- | :--- |
| `org.xerial:sqlite-jdbc` | Módulo principal (`miscompras-backend-srv`) | Driver JDBC SQLite para Turso embebido/local y tests rápidos sin Docker | Última estable `3.49.x` / `3.50.x`; 100% compatible con Exposed `1.6.2` (`SQLiteDialect`) y Flyway `13.15.0`. |
| Driver JDBC libSQL para Turso (ej. artefacto oficial/compatible `libsql-jdbc` o wrapper JNI) | Módulo principal (`miscompras-backend-srv`) | Conexión JDBC directa a Turso en la nube (`libsql://`) sin REST API | Validar disponibilidad en Maven Central y compatibilidad con Java 21 + Exposed `1.6.2` al abrir Fase 1.3; fallback sin fricción: réplica embebida vía `sqlite-jdbc`. |
| `org.flywaydb:flyway-core` (ya en `13.15.0`) | Ya presente en `libs.versions.toml` | Soporte integrado para SQLite (`SQLiteDatabaseType`) | Verificar en Fase 1.3 si Flyway `13.15.0` mantiene `SQLiteDatabaseType` dentro de `flyway-core` o requiere artefacto separado; mantener `flyway-database-postgresql` para producción. |
| `exposed-json` (en `libs.versions.toml`) | Revisar en Fase 1.3 | Actualmente en `bundles.exposed` | Puede conservarse sin usar columnas `jsonb(...)` en tablas compartidas, o retirarse del bundle si todo `EncryptedEnvelope` se persiste en `text(...)` portable. |

---

## 5. Consecuencias

### Positivas
- **Cero acoplamiento a proveedor:** cambiar entre Turso y PostgreSQL es una decisión de configuración (`DB_ENGINE`) y Composition Root (`DatabaseModule`).
- **Tests ultrarrápidos:** los repositorios Exposed pueden probarse contra SQLite en memoria/archivo en milisegundos además de los tests de integración contra PostgreSQL real en Testcontainers.
- **Costos controlados en Dev/QA/Staging** sin sacrificar fidelidad relacional ni SQL real (Exposed DSL).

### Trade-offs / Costos asumidos
- **Doble mantenimiento de scripts Flyway** (`db/migration/sqlite` y `db/migration/postgresql`), mitigado con convenciones de tipos portables y pruebas automáticas sobre ambos motores.
- **Restricción intencional de DDL:** no se utilizarán features exclusivas de PostgreSQL (JSONB queries, triggers complejos, tipos nativos) en tablas compartidas, lo cual además refuerza la frontera Zero-Knowledge E2EE.

---

## 6. Reglas de Seguridad SQL, Anti-Inyección y Normalización 3NF/BCNF (Fase 2.1)

### 6.1 Anti-Inyección SQL Estricta
- Toda consulta, inserción, actualización y borrado en **Exposed `1.6.2`** debe usar exclusivamente el **DSL tipado** (`Table`, `selectAll().where { ... }`, `insert { ... }`, `update { ... }`), el cual compila siempre a `PreparedStatement` parametrizado.
- **Prohibido** ejecutar `exec(...)` con interpolación de strings (`$var`) o concatenación SQL en repositorios o servicios de negocio.
- Cualquier ordenamiento o filtro dinámico futuro deberá resolverse mediante **enums o allowlists** declarados en `:contracts` mapeados explícitamente a columnas Exposed.
- **Cero exposición de errores SQL:** `StatusPages` captura toda `Throwable` (incluyendo `SQLException` / `ExposedSQLException`) y responde únicamente con `ApiErrorCode.INTERNAL_ERROR` genérico y `requestId`, sin filtrar nombres de tablas, columnas ni constraints al cliente HTTP.

### 6.2 Normalización 3NF/BCNF y FKs Compuestas Anti-IDOR
- **FKs compuestas anti-IDOR:** Las tablas `cards(room_id, created_by_user_id)`, `room_invites(room_id, created_by_user_id)`, `timeline_events(room_id, actor_user_id)` y `settlements(room_id, payer_user_id)` / `(room_id, payee_user_id)` referencian la clave primaria compuesta `room_members(room_id, user_id)` con `ON DELETE RESTRICT`. Esto garantiza a nivel de motor de base de datos que ningún registro pueda asociarse a un usuario que no pertenezca a la sala.
- **Política `ON DELETE RESTRICT` global:** Todas las llaves foráneas en `V2` usan `ON DELETE RESTRICT` para blindar el modelo de borrado lógico (`deleted_at_epoch_ms` + `restore_cooldown_until_epoch_ms`) contra eliminaciones físicas en cascada accidentales.
- **Separación de conceptos (`room_members.payment_status` vs `settlements.payment_status`):**
  - `room_members.payment_status` (y `payment_proof_blob_id`) modela el estado de pago individual del miembro dentro de la sala (`MemberRepository.updatePaymentStatus`).
  - `settlements.payment_status` modela el estado de una liquidación bilateral específica entre `payer_user_id` y `payee_user_id` (`SettlementRepository`).
  - Al modelar hechos de dominio distintos, no existe duplicación transitiva ni anomalía de actualización.
- **Decisión sobre `rooms.current_sequence`:** Se mantiene `current_sequence BIGINT NOT NULL DEFAULT 0` directamente en `rooms` para simplificar las consultas de resumen de sala y la sincronización inicial (`SequencePageRequest`) en `V2` sin añadir una tabla extra. Si en el futuro se detecta contención de locks sobre `rooms` en PostgreSQL de alta concurrencia, podrá extraerse a `room_sequences(room_id PK/FK, last_sequence)` en una migración posterior sin romper `:contracts`.
- **Invariantes `CHECK` portables (SQLite + PostgreSQL):** Se imponen `CHECK` numéricos/relacionales portables (`version >= 1`, `current_sequence >= 0`, `envelope_byte_size > 0`, `payer_user_id <> payee_user_id`, `max_uses > 0 AND current_uses >= 0 AND current_uses <= max_uses`, `expires_at_epoch_ms > created_at_epoch_ms`) evitando `CHECK` rígidos sobre valores de enums `VARCHAR` para permitir evolución de `com.miscompras.core` sin recrear tablas en SQLite/Turso.
- **Cero listas serializadas ni atributos redundantes de usuario:** Toda información sensible de usuario viaja exclusivamente en columnas opacas `encrypted_*` / `encrypted_envelope` (`TEXT`) bajo frontera Zero-Knowledge E2EE.
