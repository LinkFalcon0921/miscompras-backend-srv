# Referencia de Configuración, Variables de Entorno y Release `0.8.0`

Este documento centraliza todo lo implementado en la versión **0.8.0** y la referencia completa de variables de entorno, propiedades `.properties`, valores por defecto y reglas *fail-fast* cargadas por [`DefaultEnvConfigLoader`](../src/main/kotlin/com/miscompras/backend/config/DefaultEnvConfigLoader.kt).

---

## 1. Resumen de Arquitectura `0.8.0` (Sesiones Anónimas Persistidas en BD)

### 1.1 Contratos Segregados (`:contracts`)

- **`AnonymousSessionService` / `AuthIdentityPort`:**
  - `createOrResumeAnonymous(request: AnonymousSessionRequest): AuthSessionResponse`
  - `refreshSession(request: RefreshTokenRequest): AuthSessionResponse`
  - `logout(userId: String): AuthLogoutResponse`
- **`DeviceBindingStore`:** puerto JDBC síncrono para persistencia en BD relacional (`findActiveByDeviceHash`, `findByRefreshTokenHash`, `create`, `rotateRefreshToken`, `revokeByUserId`, `deleteByDeviceHash`).
- **DTOs e invariantes de seguridad:**
  - `AnonymousSessionRequest` (`device_installation_id`), `RefreshTokenRequest` (`refresh_token`), `AuthSessionResponse` (`access_token`, `refresh_token`, `user_id`, `account_state = "anonymous"`, `expires_at`), `AuthLogoutResponse` (`revoked`), `AnonymousSessionRecord`.
  - Redacción obligatoria en `toString()` mediante `SafeObjectLogFormatter` (`email`, `device_installation_id`, `device_hash`, `pepper` y tokens nunca aparecen en texto plano).
  - `Logging.kt` redacta las rutas `/v1/auth/*` en los logs (`$method $path [redacted-auth] -> $status`).

### 1.2 Persistencia Dual SQLite / PostgreSQL (`V3`)

- **Migraciones Flyway:**
  - `src/main/resources/db/migration/sqlite/V3__anonymous_auth_sessions.sql`
  - `src/main/resources/db/migration/postgresql/V3__anonymous_auth_sessions.sql`
- **Tabla `anonymous_auth_sessions`:**
  - `id` (`VARCHAR(36) PK`)
  - `device_hash` (`VARCHAR(128) UNIQUE`, SHA-256 con `ANON_DEVICE_HASH_PEPPER`)
  - `user_id` (`VARCHAR(36)`, indexado en `idx_anon_sessions_user_id`)
  - `refresh_token_hash` (`VARCHAR(128) UNIQUE`, nunca en texto plano)
  - `created_at_epoch_ms` (`BIGINT`)
  - `expires_at_epoch_ms` (`BIGINT`, indexado en `idx_anon_sessions_expires_at`, con check `expires_at_epoch_ms > created_at_epoch_ms`)
  - `revoked_at_epoch_ms` (`BIGINT`, `NULL` mientras la sesión está activa)
- **Por qué `expires_at` vive en BD (no en Valkey):**
  - Evita saturar memoria en Valkey para sesiones de larga duración (hasta 72 horas / 3 días).
  - Mantiene intacta la fecha de expiración de sesiones ya emitidas aunque cambie `ANON_ACCOUNT_TTL_HOURS` en un despliegue posterior.

### 1.3 Nota Operativa sobre `JWT_MODE`

- `POST /v1/auth/anonymous` y `POST /v1/auth/refresh` requieren emitir `access_token` mediante `TokenIssuer` (activo en `JWT_MODE=hmac`).
- Si el servicio opera en `JWT_MODE=jwks` (donde solo existe `TokenVerifier` de Rauthy OIDC), las rutas `/v1/rooms/**`, `/snapshot` y `/stream` mantienen verificación JWKS intacta, y los endpoints anónimos responden `503 SERVICE_UNAVAILABLE` hasta integrar un emisor/federación dedicado.

---

## 2. Prioridad de Carga de Configuración

`DefaultHierarchicalConfigSource` resuelve cada clave en orden:
1. Propiedad `.properties` (si existe).
2. Variable de entorno (`.env` o entorno del SO).
3. Valor por defecto seguro (si la variable es opcional).

Todas las variables booleanas pasan por `parseStrictBoolean` (`true`, `false`, `on`, `off`, case-insensitive). Cualquier otro valor aborta el arranque con `ConfigValidationException` sin exponer secretos.

---

## 3. Tabla Completa de Variables de Entorno y Valores por Defecto

### 3.1 Servidor, Entorno y Versionado

| Variable de Entorno | Clave `.properties` | Obligatoria | Valor por Defecto | Validación / Notas |
| :--- | :--- | :--- | :--- | :--- |
| `APP_ENV` | `app.env` | **Sí** | — | `local`, `dev`, `qa`, `staging`, `production`. |
| `HOST` | `server.host` | No | `0.0.0.0` | No vacío. |
| `PORT` | `server.port` | No | `8080` | Entero `1..65535`. |
| `LOG_LEVEL` | `logging.level` | No | `INFO` | `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR`. |
| `APP_VERSION` | `app.version` | No | `0.8.0` | Formato `MAJOR.MINOR.HOTFIX`. |
| `CORE_VERSION` | `core.version` | No | `0.8.0` | Formato `MAJOR.MINOR.HOTFIX`. |
| `GIT_COMMIT_SHA` | `app.commitSha` | No | `null` | Opcional; si se define, no vacío. |

### 3.2 Base de Datos y Persistencia Dual (`DB_ACCESS_MODE`, SQLite / PostgreSQL)

| Variable de Entorno | Clave `.properties` | Obligatoria | Valor por Defecto | Validación / Notas |
| :--- | :--- | :--- | :--- | :--- |
| `DB_ACCESS_MODE` | `db.accessMode` | No | `jdbc` | `jdbc` activo; `r2dbc` reservado (falla *fail-fast* si se selecciona). |
| `DATABASE_URL` | `db.url` | **Sí** | — | `jdbc:postgresql://...` o `jdbc:sqlite:...`. |
| `DB_ENGINE` | `db.engine` | No | Inferido de `DATABASE_URL` | `postgres`/`postgresql` o `turso`/`tursosql`/`sqlite`. |
| `DATABASE_USER` | `db.user` | Sí (PostgreSQL) | — | No vacío en PostgreSQL. |
| `DATABASE_PASSWORD` | `db.password` | Sí (PostgreSQL) | — | No vacío en PostgreSQL. |
| `FLYWAY_DATABASE_URL` | `db.flywayUrl` | No | `DATABASE_URL` | Recomendado apuntar a Session Pooler `:5432` en Supabase. |
| `DATABASE_READ_REPLICA_URLS` | `db.readReplicaUrls` | No | `""` (vacío) | Lista separada por comas (PostgreSQL). |
| `DB_POSTGRES_MAX_POOL_SIZE` | `db.postgres.maxPoolSize` | No | `10` | Entero `1..100`. |
| `DB_TURSO_MAX_POOL_SIZE` | `db.turso.maxPoolSize` | No | `1` | Entero `1..10`. |
| `DB_TURSO_ENABLE_WAL` | `db.turso.enableWal` | No | `true` | Booleano estricto. |
| `DB_TURSO_ENFORCE_FOREIGN_KEYS` | `db.turso.enforceForeignKeys` | No | `true` | Booleano estricto. |
| `DB_TURSO_BUSY_TIMEOUT_MS` | `db.turso.busyTimeoutMs` | No | `5000` | `>= 0` ms. |
| `TURSO_AUTH_TOKEN` | `db.turso.authToken` | No | `null` | Token opcional libSQL. |
| `TURSO_EMBEDDED_REPLICA_PATH` | `db.turso.embeddedReplicaPath` | No | `null` | Ruta local opcional. |
| `TURSO_SYNC_INTERVAL_SECONDS` | `db.turso.syncIntervalSeconds` | No | `30` | `>= 1` s. |

### 3.3 Estado Distribuido — Valkey / Redis (fallback `InMemory`)

| Variable de Entorno | Clave `.properties` | Obligatoria | Valor por Defecto | Validación / Notas |
| :--- | :--- | :--- | :--- | :--- |
| `REDIS_ENABLED` | `redis.enabled` | No | `false` (o `true` si `CACHE_ENGINE=redis`) | Booleano estricto. |
| `REDIS_URI` | `redis.uri` | Sí si `REDIS_ENABLED=true` | `""` | Debe iniciar con `redis://` o `rediss://` (fallback `REDIS_URL`). |
| `REDIS_CONNECT_TIMEOUT_MS` | `redis.connectTimeoutMs` | No | `2000` | `> 0` ms. |
| `REDIS_COMMAND_TIMEOUT_MS` | `redis.commandTimeoutMs` | No | `1000` | `> 0` ms. |
| `REDIS_KEY_PREFIX` | `redis.keyPrefix` | No | `mc` | No vacío y sin `:`. |
| `REDIS_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS` | `redis.idempotencyInProgressTtlSeconds` | No | `60` | `> 0` s. |
| `REDIS_IDEMPOTENCY_COMPLETED_TTL_SECONDS` | `redis.idempotencyCompletedTtlSeconds` | No | `86400` | `> 0` s. |
| `CACHE_IN_MEMORY_MAX_ENTRIES` | `cache.inMemory.maxEntries` | No | `10000` | `>= 1`. |

### 3.4 Seguridad JWT, CORS, Rate Limiting y Sesiones Anónimas (`0.8.0`)

| Variable de Entorno | Clave `.properties` | Obligatoria | Valor por Defecto | Validación / Notas |
| :--- | :--- | :--- | :--- | :--- |
| `JWT_MODE` | `jwt.mode` | No | `hmac` | `hmac` o `jwks` (`production` exige `jwks`). |
| `JWT_ISSUER` | `jwt.issuer` | **Sí** | — | No vacío. |
| `JWT_AUDIENCE` | `jwt.audience` | **Sí** | — | No vacío. |
| `JWT_REALM` | `jwt.realm` | No | `miscompras-api` | No vacío. |
| `JWT_SECRET` | `jwt.secret` | Sí si `JWT_MODE=hmac` | `""` | Mínimo `32` bytes en UTF-8. |
| `JWT_EXPIRATION_SECONDS` | `jwt.expirationSeconds` | No | `3600` | `> 0` s. |
| `JWT_LEEWAY_SECONDS` | `jwt.leewaySeconds` | No | `0` | `0..5` s. |
| `JWT_JWKS_URL` | `jwt.jwksUrl` | Sí si `JWT_MODE=jwks` | `null` | `https://` obligatorio en `staging`/`production`. |
| `JWT_JWKS_CACHE_SIZE` | `jwt.jwksCacheSize` | No | `10` | `> 0`. |
| `JWT_JWKS_CACHE_TTL_SECONDS` | `jwt.jwksCacheTtlSeconds` | No | `3600` | `> 0` s. |
| `JWT_JWKS_RATE_LIMIT_BUCKET_SIZE` | `jwt.jwksRateLimitBucketSize` | No | `10` | `> 0`. |
| `JWT_JWKS_CONNECT_TIMEOUT_MS` | `jwt.jwksConnectTimeoutMs` | No | `2000` | `> 0` ms. |
| `JWT_JWKS_READ_TIMEOUT_MS` | `jwt.jwksReadTimeoutMs` | No | `3000` | `> 0` ms. |
| `ANON_ACCOUNT_TTL_HOURS` | `auth.anonymous.ttlHours` | No | `72` | **Rango estricto `1..72` h** (`<= 0` o `> 72` aborta arranque). |
| `ANON_DEVICE_HASH_PEPPER` | `auth.anonymous.deviceHashPepper` | No | `miscompras-local-dev-anonymous-pepper` | Usar secreto único en `staging`/`production`. |
| `CORS_ALLOWED_ORIGINS` | `cors.allowedOrigins` | **Sí** | — | Lista separada por comas (`*` prohibido en `production`). |
| `CORS_TRUST_FORWARDED_HEADERS` | `cors.trustForwardedHeaders` | No | `false` | Booleano estricto. |
| `RATE_LIMIT_DEFAULT_RPM` | `rateLimit.defaultRequestsPerMinute` | No | `120` | `> 0` (`API_AUTHENTICATED`). |
| `RATE_LIMIT_AUTH_RPM` | `rateLimit.authRequestsPerMinute` | No | `10` | `> 0` (`AUTH_ANONYMOUS` y `AUTH_STRICT`). |
| `RATE_LIMIT_MUTATIONS_RPM` | `rateLimit.mutationsRequestsPerMinute` | No | `60` | `> 0` (`API_MUTATIONS`). |
| `RATE_LIMIT_PUBLIC_BOOTSTRAP_RPM` | `rateLimit.publicBootstrapRequestsPerMinute` | No | `60` | `> 0` (`PUBLIC_BOOTSTRAP`). |
| `RATE_LIMIT_REFILL_SECONDS` | `rateLimit.refillPeriodSeconds` | No | `60` | `> 0` s. |

### 3.5 Políticas E2EE, Paginación, SSE y Feature Flags

| Variable de Entorno | Clave `.properties` | Obligatoria | Valor por Defecto | Validación / Notas |
| :--- | :--- | :--- | :--- | :--- |
| `E2EE_MAX_PAYLOAD_BYTES` | `e2ee.maxPayloadBytes` | No | `65536` | `>= 1` byte. |
| `E2EE_ALLOWED_ALGORITHMS` | `e2ee.allowedAlgorithms` | No | `AES-256-GCM` | Lista separada por comas. |
| `MEDIA_MAX_BLOB_BYTES` | `media.maxBlobBytes` | No | `5242880` | `>= 1` byte (5 MiB). |
| `PAGINATION_DEFAULT_PAGE_SIZE` | `pagination.defaultPageSize` | No | `20` | `>= 1` y `<= maxPageSize`. |
| `PAGINATION_MAX_PAGE_SIZE` | `pagination.maxPageSize` | No | `100` | `>= defaultPageSize`. |
| `PAGINATION_MAX_OFFLINE_MUTATIONS_BATCH` | `pagination.maxOfflineMutationsBatch` | No | `50` | `>= 1`. |
| `SSE_HEARTBEAT_INTERVAL_SECONDS` | `sse.heartbeatIntervalSeconds` | No | `25` | `> 0` s. |
| `SSE_REPLAY_PAGE_LIMIT` | `sse.replayPageLimit` | No | `200` | `> 0`. |
| `FEATURE_RATE_LIMITING_ENABLED` | `feature.rateLimiting.enabled` | No | `true` | Booleano estricto. |
| `FEATURE_CACHE_ENABLED` | `feature.cache.enabled` | No | `true` | Booleano estricto. |
| `FEATURE_SSE_ENABLED` | `feature.sse.enabled` | No | `true` | Booleano estricto (expuesto en bootstrap). |
| `FEATURE_DB_READ_REPLICA_ROUTING_ENABLED` | `feature.db.readReplicaRouting.enabled` | No | `false` | Booleano estricto. |
| `FEATURE_DB_TURSO_EMBEDDED_REPLICA_ENABLED` | `feature.db.tursoEmbeddedReplica.enabled` | No | `false` | Booleano estricto. |
| `FEATURE_E2EE_STRICT_AAD_REQUIRED` | `feature.e2ee.strictAadRequired` | No | `false` | Booleano estricto (expuesto en bootstrap). |
| `FEATURE_SECURITY_CLIENT_ATTESTATION_ENFORCED` | `feature.security.clientAttestationEnforced` | No | `false` | Booleano estricto (expuesto en bootstrap). |
| `FEATURE_MEDIA_CLOUD_BACKUP_ENABLED` | `feature.media.cloudBackupEnabled` | No | `false` | Booleano estricto (expuesto en bootstrap). |
| `FEATURE_E2EE_KEY_ROTATION_ON_EPHEMERAL_EXPIRY` | `feature.e2ee.keyRotationOnEphemeralExpiry` | No | `false` | Booleano estricto (expuesto en bootstrap). |
| `FEATURE_AUTH_ANONYMOUS_ENABLED` | `feature.auth.anonymous.enabled` | No | `false` | **Nuevo `0.8.0`**. Booleano estricto (expuesto en bootstrap). |
| `FLAGS_PROVIDER_MODE` | `flags.providerMode` | No | `env` | `env` o `unleash`. |
| `UNLEASH_ENABLED` | `unleash.enabled` | No | `false` | Booleano estricto. |
| `BOOTSTRAP_BACKEND_SECRET` / `BOOTSTRAP_BACKEND_SECRETS` | `bootstrap.backendSecret` / `bootstrap.backendSecrets` | No | `null` | Requerido para consultar `/v1/bootstrap/config?platform=BACKEND`. |
