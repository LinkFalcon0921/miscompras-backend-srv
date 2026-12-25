# Fase 3 — Plan Técnico de BFF Stateless (`0.4.0` – `0.6.0`)

Este documento define el plan técnico oficial de la **Fase 3 (`0.4.0` – `0.6.0`)** de `miscompras-backend-srv` para completar la transición a un **BFF 100% stateless** sobre Ktor `3.6.3` CIO, Valkey, Rauthy OIDC/JWKS y Traefik, cumpliendo estrictamente `GEMINI.md` y los ADRs [ADR-001](adr/ADR-001-dual-database-turso-postgres.md), [ADR-002](adr/ADR-002-valkey-stateless-state.md) y [ADR-003](adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md).

---

## 1. Auditoría `Shared-Core First` contra `miscompras-shared-core:0.3.1`

Inspección realizada en modo solo lectura sobre `../../libs/miscompras-shared-core` (`version=0.3.1`, `ApiConstants.kt`, `ApiErrors.kt`, `RoomEvent.kt`, `Contracts.kt`, `PaginationContracts.kt`).

| Elemento auditado | Estado en `core:0.3.1` | Ubicación / Valor exacto en Core | Impacto / Acción requerida antes de entrega |
| :--- | :---: | :--- | :--- |
| `ApiHeaders.IDEMPOTENCY_KEY` | **Existe** | `ApiConstants.kt` (`"Idempotency-Key"`) | Listo para usar en `0.4.0`. |
| `ApiErrorCode` conflicto de idempotencia | **Existe** (nombre exacto: `IDEMPOTENCY_CONFLICT`) | `ApiErrors.kt` (`IDEMPOTENCY_CONFLICT`; **no** existe `IDEMPOTENCY_KEY_CONFLICT`) | Usar `ApiErrorCode.IDEMPOTENCY_CONFLICT` para `409` por payload distinto. |
| `ApiErrorCode.IDEMPOTENCY_IN_PROGRESS` | **NO existe** | Ausente en `ApiErrors.kt` | **Bloqueante para `0.4.0`:** requiere bump `MINOR` en Core (`0.3.1` → `0.4.0`) para añadir `IDEMPOTENCY_IN_PROGRESS` (y opcionalmente `ApiHeaders.RETRY_AFTER`) antes de implementarlo en backend. |
| Contratos SSE (`0.4.1`) | **Base completa** | `RoomEvent.kt` (`RoomEventEnvelope`, `RoomEvent` con 25 variantes incl. `Heartbeat`, `Card*`, `DecisionPing*`, `Member*`, `Room*`, `Checkout*`, `ResyncRequired`), `ApiRoutes.ROOM_STREAM`, `ApiHeaders.BASE_SEQUENCE_NUMBER` | Evaluar antes de `0.4.1` si hace falta constante `ApiHeaders.LAST_EVENT_ID` para reconexión SSE estándar. |
| Contratos REST (`0.4.2`) | **Mayoría existente** | `ApiRoutes` (bootstrap, profile, preferences, rooms, invites, cards, pings, media, snapshot, timeline, reconcile, checkout) + `Contracts.kt` (`*Request`/`*Response`) + `PaginationContracts.kt` (`SequencePageRequest`/`SequencePageResult`) | Auditar antes de `0.4.2` si faltan DTOs de lectura/listado (ej. `GetProfileResponse`, `ListRoomsResponse`, `ListCardsResponse`) en `Contracts.kt` y publicar bump en Core si aplica. |

> **Conclusión operativa para `0.4.0`:** `0.4.0` **NO** debe arrancar su implementación de respuesta `IN_PROGRESS` directamente en backend con códigos ad-hoc locales. Según la regla *Shared-Core First* (`GEMINI.md` §3), primero se debe publicar `miscompras-shared-core:0.4.0` con `ApiErrorCode.IDEMPOTENCY_IN_PROGRESS` (y opcionalmente `ApiHeaders.RETRY_AFTER`), y luego actualizar `miscompras-core` en `gradle/libs.versions.toml` del backend.

---

## 2. Desglose por Entregas (`0.4.0` – `0.6.0`)

### Entrega `0.4.0` — Valkey + Idempotencia Atómica + Pub/Sub + Rate Limit Distribuido
*Objetivo:* eliminar el estado en memoria de la JVM para caché, idempotencia, rate limiting y pub/sub ([ADR-002](adr/ADR-002-valkey-stateless-state.md)).

- **Contratos (`:contracts`):**
  - Extender `IdempotencyCheckResult` en `IdempotencyContracts.kt` con el estado `InProgress(retryAfterSeconds: Long)` mapeado a `ApiErrorCode.IDEMPOTENCY_IN_PROGRESS`.
  - Añadir método `delete(idempotencyKey, actorId, routeKey)` en `IdempotencyStore` para limpieza en errores `5xx`.
  - Definir puerto `DistributedRateLimiter` (o extensión de `RateLimitConfig`) desacoplado de Lettuce, más `CacheEngineConfig` con soporte explícito para `REDIS_ENABLED` (`Valkey`/`Redis` vs `InMemory`).
- **Dominio (`Idempotency` / `RateLimit`):**
  - Política de hash `SHA-256` determinista del cuerpo + `routeKey`.
  - Regla de scoping estricto `mc:{env}:idem:{userId}:{idempotencyKey}` (anti-colisión / anti-IDOR).
  - Orquestación: `SET NX EX` -> `Proceed` -> ejecución -> guardar respuesta (`2xx` en `COMPLETED`) o `release()` en `4xx`/`5xx`/cancelación dentro de `NonCancellable`; si existe y está `IN_PROGRESS` -> `409` + `Retry-After`; si existe con distinto `SHA-256` -> `409` (`IDEMPOTENCY_CONFLICT`).
- **Implementaciones (`infrastructure/` + `di/` + `plugins/`):**
  - `DefaultValkeyCacheStore` y `DefaultInMemoryCacheStore` (`CacheStore`).
  - `DefaultValkeyIdempotencyStore` y `DefaultInMemoryIdempotencyStore` (`IdempotencyStore`).
  - `DefaultValkeyRealtimeBroadcaster` usando `StatefulRedisPubSubConnection` dedicada, separada de `StatefulRedisConnection` de comandos, y `DefaultInMemoryRealtimeBroadcaster`.
  - `DefaultValkeyRateLimiter` integrado en Ktor `RateLimit` por `userId`.
  - `CacheAndRealtimeModule.kt` en Koin conmutando por `REDIS_ENABLED` y registrando los componentes en `HealthCheckPort` para `/health/ready`.

### Entrega `0.5.0` — Rauthy (OIDC/JWKS) + Ktor SSE en Tiempo Real (`com.miscompras.core:0.5.0`)
*Objetivo:* delegar autenticación a Rauthy (`RS256` + JWKS) y habilitar streaming SSE Zero-Knowledge multi-réplica sobre `ApiRoutes.ROOM_STREAM` ([ADR-003](adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md)).

- **Contratos (`:contracts`):**
  - Extender `JwtConfig` con `JwtMode` (`HMAC` / `JWKS` + guardrails fail-fast en `PRODUCTION` exigiendo `jwks` + `https://`) y añadir `SseConfig` (`heartbeatIntervalSeconds`, `replayPageLimit`) en `ConfigContracts.kt`.
  - Reemplazar `RoomEventEnvelope` por `RoomBroadcastMessage` (`TimelineEvent(RealtimeEventEnvelope)`, `MemberRevoked`, `RoomDeleted`), añadir `RealtimePublisherPort` y `RoomRealtimeService` (`authorizeStream` + `streamEvents`) en `RealtimeContracts.kt` sin imports de Ktor ni Lettuce.
- **Dominio:**
  - `DefaultRoomRealtimeService`: admisión pre-SSE anti-IDOR (`403`/`404`/`422`), cursor por defecto solo en vivo (`latestSequence`), replay sin huecos vía `TimelineService` + `RealtimeResyncRequiredPayload`, continuidad estricta ante reordenamiento Pub/Sub, cierre activo ante `MemberRevoked`/`RoomDeleted` y heartbeats periódicos.
  - `DefaultRealtimePublisher`: publicación post-commit best-effort tras `TransactionRunner` en `Room`, `Member`, `Invite.redeemInvite`, `Card` y `Settlement`.
- **Implementaciones (`infrastructure/` + `di/` + `routes/`):**
  - `DefaultJwksJwtVerifierProvider` (`Algorithm.RSA256(RSAKeyProvider)` con `JwkProviderBuilder`, caché, rate limit, timeouts 2–3 s y `ClockProvider`), `UnsupportedJwksTokenService` y validación dual en `Security.kt` (`typ` en payload, `jti` opcional con `tokenId` determinista Zero-Knowledge).
  - Ruta SSE `GET /v1/rooms/{roomId}/stream` (`ApiRoutes.ROOM_STREAM`) con hook pre-SSE `on(AuthenticationChecked)`, `Cache-Control: no-cache`, `X-Accel-Buffering: no`, `authenticate("auth-jwt")` y `API_AUTHENTICATED`.
  - Guía operativa [`docs/how-to/RAUTHY_OIDC_JWKS_DOKPLOY.md`](how-to/RAUTHY_OIDC_JWKS_DOKPLOY.md).

### Entrega `0.6.0` — API REST Core (25 Endpoints) + Suite Testcontainers PostgreSQL 16 & Valkey 8 (`com.miscompras.core:0.6.0`)
*Objetivo:* exponer los 25 endpoints REST Zero-Knowledge correspondientes a los 6 servicios de dominio existentes (`Room`, `Member`, `Invite`, `Card`, `Timeline`, `Settlement`) y validar el sistema completo con contenedores reales de PostgreSQL 16 y Valkey 8.

- **Alcance cerrado `0.6.0` vs diferido a `0.7.0` (Fase 4 — Dominio Extendido):**
  - **Incluido en `0.6.0`:** 25 endpoints REST (`6 Rooms`, `4 Members`, `4 Invites`, `6 Cards`, `1 Timeline`, `4 Settlements`), idempotencia HTTP canónica (`método + path concreto + query ordenada + rawRequestBody`, persistiendo solo `2xx`, TTL corto de `90s` en creación de invitaciones y liberación en `4xx`/`5xx`/cancelación), rate limiting de 3 niveles (`API_AUTHENTICATED` 120 rpm, `API_MUTATIONS` 60 rpm, `AUTH_STRICT` 20 rpm por `userId`), aislamiento `READ_COMMITTED` en PostgreSQL + mapeo `503` retryable en `SqlExceptionMapper`, y suites Testcontainers `2.0.5` contra PostgreSQL 16 + Valkey 8.
  - **Diferido a `0.7.0`:** endpoints y servicios de `Snapshot`, `Reconcile` offline, `Decision Pings`, `Media`, `Checkout` adicional, `Account` y paridad de integración Turso/SQLite.
- **Implementaciones (`routes/` + `plugins/` + `integrationTest/`):**
  - `IdempotencyRouteSupport.kt`, `DomainDtoMappers.kt` y los 6 módulos `RoomRoutes`, `MemberRoutes`, `InviteRoutes`, `CardRoutes`, `TimelineRoutes` y `SettlementRoutes`.
  - `./gradlew check` desacoplado de `integrationTest` (100% offline sin Docker); `./gradlew integrationTest` independiente en local con Docker y en `.github/workflows/ci.yml`.

---

## 3. Definition of Done (DoD) Verificable

| Entrega | Criterios obligatorios de aceptación |
| :--- | :--- |
| **`0.4.0`** | 1. `miscompras-shared-core:0.4.0` publicado en GitHub Packages y consumido sin `-PuseLocalCore=true`.<br>2. `./gradlew ktlintCheck test koverVerify` en verde (`>= 80%`) con `REDIS_ENABLED=false` (`InMemory`).<br>3. `./gradlew integrationTest` en verde con Testcontainers **Valkey** verificando `SET NX EX`, `409` conflicto `SHA-256`, `409` `IN_PROGRESS` + `Retry-After`, borrado en `5xx`, Pub/Sub con conexión dedicada y `/health/ready`.<br>4. Koin `verify()` en verde. |
| **`0.5.0`** | 1. `com.miscompras.core:0.5.0` resuelto desde GitHub Packages sin `-PuseLocalCore=true`.<br>2. `JwksVerifierSpec` probado en `RS256` con servidor JWKS mock, rotación de `kid`, claims Rauthy y rechazo de tokens inválidos.<br>3. `RoomSseRoutesSpec` (`testApplication` + `ktorLibs.client.sse`) verificando anti-IDOR `403`/`404` JSON, replay ordenado con deduplicación/huecos, recepción en vivo, revocación activa y heartbeats.<br>4. `./gradlew ktlintCheck test :contracts:koverVerify compileKotlin` en verde. |
| **`0.6.0`** | 1. Los 25 endpoints REST de los 6 servicios core implementados sobre `com.miscompras.core:0.6.0` con JWT, rate limiting en 3 perfiles (`API_AUTHENTICATED`/`API_MUTATIONS`/`AUTH_STRICT`) e idempotencia HTTP canónica.<br>2. Cero fugas Zero-Knowledge (`tokenHash`, `encryptedMemberKey`) en logs o respuestas.<br>3. `./gradlew ktlintCheck test :contracts:koverVerify compileKotlin` en verde 100% offline sin Docker y `./gradlew integrationTest` (PostgreSQL 16 + Valkey 8) en verde en local con Docker y en CI. |
