# Testing & Environment Matrix (`miscompras-backend-srv`)

Guía operativa para ejecutar pruebas locales en **SQLite**, matriz de entornos en **Docker / Testcontainers** desde Gradle (Windows y Linux/Debian) y conectar el repositorio externo de pruebas de carga y concurrencia.

---

## 1. Contrato estricto de booleanos en `.env` / `.properties`

Todas las variables booleanas (incluidas `REDIS_ENABLED`, `UNLEASH_ENABLED`, `FLAGS_CACHE_ENABLED` y `FEATURE_*`) pasan por un único parser estricto (`ConfigParsingContext.parseStrictBoolean`):

- **Valores válidos (case-insensitive):** `true`, `false`, `on`, `off`.
- **Variable ausente o vacía:** aplica el default documentado (`false` para `REDIS_ENABLED` si `CACHE_ENGINE != redis`, `false` para `UNLEASH_ENABLED`).
- **Cualquier otro texto** (p. ej. `tru`, `yes`, `1`, `2`): **aborta el arranque** agrupando el error en `ConfigValidationException` sin fallback silencioso.

### Modo de persistencia (`DB_ACCESS_MODE`)

- **Activo:** `jdbc` (default si se omite; usa Exposed + HikariCP / SQLite / Turso / PostgreSQL con migraciones duales Flyway `V1`–`V3`).
- **Reservado:** `r2dbc` (aborta el arranque con `ConfigValidationException` hasta habilitar el driver no bloqueante).

### Sesiones Anónimas y `AuthProviderManager` (`0.8.0`–`0.8.3`)

- **`AUTH_PROVIDER`:** `local_hmac` | `rauthy_jwks` (inferido automáticamente desde `JWT_MODE` si se omite; `supabase` está reservado para `0.9.0` y falla rápido con `ConfigValidationException`).
- **`FEATURE_AUTH_ANONYMOUS_ENABLED`:** default `false` (booleano estricto). Habilita `POST /v1/auth/anonymous`, `/v1/auth/refresh` y `/v1/auth/logout`.
- **`FEATURE_AUTH_ANONYMOUS_DYNAMIC_TTL_ENABLED`:** default `false` (booleano estricto). Activa el TTL dinámico `24 h` base → `72 h` al crear sala o canjear invitación.
- **`ANON_ACCOUNT_TTL_HOURS`:** default `72` (rango estricto `1..72` horas; valores `<= 0` o `> 72` abortan con `ConfigValidationException`).
- **`ANON_ACCOUNT_BASE_TTL_HOURS`:** default `24` (rango estricto `1..ANON_ACCOUNT_TTL_HOURS`).
- **`ANON_DEVICE_HASH_PEPPER` / `ANON_DEVICE_HASH_PREVIOUS_PEPPER`:** pepper actual y anterior opcional para rotación sin corte (*lazy re-hash* CAS); si son iguales aborta con `ConfigValidationException`.
- **`RATE_LIMIT_AUTH_ANONYMOUS_DEVICE_RPM`:** default `5` (`> 0`). Cuota por dispositivo (Etapa 2, complementaria a la cuota IP pre-body en `AUTH_ANONYMOUS`).
- **`ANON_CLEANUP_INTERVAL_SECONDS`:** default `3600` (`> 0`). Intervalo del job asíncrono de purga de sesiones vencidas/revocadas en BD.
- **`ANON_REVOKED_RETENTION_SECONDS`:** default `86400` (`>= 0`). Retención de sesiones revocadas antes de su purga física.

---

## 2. Pruebas rápidas en Local sobre SQLite (sin Docker, Turso ni Supabase)

- **Windows:**
  ```powershell
  .\gradlew.bat testSqliteLocal
  ```
- **Linux / Debian / CI:**
  ```bash
  ./gradlew testSqliteLocal
  ```

Cubre `EnvConfigMatrixSpec` (incluyendo límite de `≤ 600` líneas por archivo en `src/main` y `contracts/src/main`), `LogbackConfigurationSpec`, `RoomSnapshotRoutesSpec`, `RoomSseRoutesSpec`, `AnonymousAuthRoutesSpec`, `EnvBootstrapFlagsSpec` y `AsyncHardeningAndSolidSpec`.

---

## 3. Matriz de Entornos en Docker / Testcontainers (4 perfiles)

| Perfil | Base de datos | Valkey (`REDIS_ENABLED`) | Unleash (`UNLEASH_ENABLED`) | Logging / Validación |
| :--- | :--- | :--- | :--- | :--- |
| `sqlite-local` | SQLite local | `false` (`/health/ready` → `200 UP`, `cache: "disabled"`) | `false` | Texto + MDC `requestId` (`testSqliteLocal`) |
| `postgres-valkey-env` | PostgreSQL 17 | `true` (`200 UP`, `cache: "UP"`) | `false` (`FLAGS_CACHE_ENABLED=true`) | Bootstrap, Snapshot, SSE (`testDockerEnvMatrix`) |
| `postgres-valkey-unleash-prod` | PostgreSQL 17 | `on` | `on` (mock HTTP en contenedor) | `logback-prod.xml` JSON (`ASYNC_STDOUT` + `requestId`) |
| `invalid-fail-fast` | SQLite / env inválido | `tru` (inválido) | — | `ConfigValidationException` agrupada, cero fuga de secretos |
| `postgres-valkey-anonymous-auth` | PostgreSQL 17 (`V1`–`V4`) | `true` | `false` (`FEATURE_AUTH_ANONYMOUS_ENABLED=true`) | `session_expiring_soon`, `401 ANONYMOUS_SESSION_EXPIRED`, liberación `card_edit_lock` y cero fugas en JSON (`ASYNC_STDOUT`) |
| `postgres-valkey-rauthy-oidc` | PostgreSQL 17 (`V1`–`V4`) | `true` (`GETDEL`) | `false` (`FEATURE_AUTH_RAUTHY_OIDC_ENABLED=true`) | PKCE `S256`, `register` (`OPEN_USER_REG=true`), `handoff_code` de un solo uso y rechazo de replay (`401`) |

- **Windows:**
  ```powershell
  .\gradlew.bat testDockerEnvMatrix
  ```
- **Linux / Debian / CI:**
  ```bash
  ./gradlew testDockerEnvMatrix
  ```

CI (`.github/workflows/ci.yml`) ejecuta `testDockerEnvMatrix` y sube el reporte como artefacto `docker-env-matrix-evidence`. Para verificación post-deploy contra Staging:

```bash
BASE_URL=https://api.stg.miscompras.example.com CHECK_RAUTHY=true ./scripts/smoke-stg.sh
```

---

## 4. Guía para el repositorio externo de pruebas de carga y concurrencia

El harness de carga/estrés vive en un repositorio separado. Para apuntarlo contra `miscompras-backend-srv`:

1. **Perfil target recomendado:** `postgres-valkey-unleash-prod` (PostgreSQL + Valkey + `APP_ENV=production` con `logback-prod.xml` JSON).
2. **Endpoints críticos:**
   - `GET /health/ready` (readiness de PostgreSQL + Valkey).
   - `GET /v1/bootstrap/config` (caché L1 no bloqueante + `FlagSnapshot` `MOBILE`).
   - `GET /v1/rooms/{roomId}/snapshot` (transacción única `REPEATABLE_READ`, anti-IDOR `403 → 404`).
   - Mutaciones `POST`/`PATCH`/`DELETE` con `Idempotency-Key` (contención `SET NX EX` en Valkey y locks optimistas).
   - `GET /v1/rooms/{roomId}/stream` (SSE con buffer acotado).
3. **Feature flags relevantes:** `rate_limiting_enabled` (desactivar si se mide throughput puro sin 429; activar para validar cuotas), `sse_realtime_enabled` (`true` para streaming, `false` para validar `503 SERVICE_UNAVAILABLE`).
4. **Señales a monitorear:**
   - Saturación de `HikariCP` (`DB_POSTGRES_MAX_POOL_SIZE` vs `dbDispatcher` acotado).
   - Latencias `p95` / `p99` y tasa de `503` bajo picos.
   - Drops en buffer SSE (`liveBufferCapacity = 256` eventos por stream).
   - Hits de caché L1 (`DefaultCachedFlagProviderLink`) y descartes/cola de `ASYNC_STDOUT` (`queueSize = 1024`, `neverBlock = true`).

---

## Referencias

- [`docs/JWT_AUTH_MODES.md`](JWT_AUTH_MODES.md) — Guía completa de modos JWT (`hmac` vs `jwks`), variables de entorno y diagnóstico `401`.
