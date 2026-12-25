# Fase 3 — Plan Técnico de BFF Stateless (`0.4.0` – `0.4.2`)

Este documento define el plan técnico oficial de la **Fase 3 (`0.4.x`)** de `miscompras-backend-srv` para completar la transición a un **BFF 100% stateless** sobre Ktor `3.6.3` CIO, Valkey, Rauthy OIDC/JWKS y Traefik, cumpliendo estrictamente `GEMINI.md` y los ADRs [ADR-001](adr/ADR-001-dual-database-turso-postgres.md), [ADR-002](adr/ADR-002-valkey-stateless-state.md) y [ADR-003](adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md).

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

## 2. Desglose por Entregas (`0.4.0` – `0.4.2`)

### Entrega `0.4.0` — Valkey + Idempotencia Atómica + Pub/Sub + Rate Limit Distribuido
*Objetivo:* eliminar el estado en memoria de la JVM para caché, idempotencia, rate limiting y pub/sub ([ADR-002](adr/ADR-002-valkey-stateless-state.md)).

- **Contratos (`:contracts`):**
  - Extender `IdempotencyCheckResult` en `IdempotencyContracts.kt` con el estado `InProgress(retryAfterSeconds: Long)` mapeado a `ApiErrorCode.IDEMPOTENCY_IN_PROGRESS`.
  - Añadir método `delete(idempotencyKey, actorId, routeKey)` en `IdempotencyStore` para limpieza en errores `5xx`.
  - Definir puerto `DistributedRateLimiter` (o extensión de `RateLimitConfig`) desacoplado de Lettuce, más `CacheEngineConfig` con soporte explícito para `REDIS_ENABLED` (`Valkey`/`Redis` vs `InMemory`).
- **Dominio (`Idempotency` / `RateLimit`):**
  - Política de hash `SHA-256` determinista del cuerpo + `routeKey`.
  - Regla de scoping estricto `mc:{env}:idem:{userId}:{idempotencyKey}` (anti-colisión / anti-IDOR).
  - Orquestación: `SET NX EX` -> `Proceed` -> ejecución -> guardar respuesta (`2xx`/`4xx` deterministas) o `DEL` en `5xx`; si existe y está `IN_PROGRESS` -> `409` + `Retry-After`; si existe con distinto `SHA-256` -> `409` (`IDEMPOTENCY_CONFLICT`).
- **Implementaciones (`infrastructure/` + `di/` + `plugins/`):**
  - `DefaultValkeyCacheStore` y `DefaultInMemoryCacheStore` (`CacheStore`).
  - `DefaultValkeyIdempotencyStore` y `DefaultInMemoryIdempotencyStore` (`IdempotencyStore`).
  - `DefaultValkeyRealtimeBroadcaster` usando `StatefulRedisPubSubConnection` dedicada, separada de `StatefulRedisConnection` de comandos, y `DefaultInMemoryRealtimeBroadcaster`.
  - `DefaultValkeyRateLimiter` integrado en Ktor `RateLimit` por `userId`.
  - `CacheAndRealtimeModule.kt` en Koin conmutando por `REDIS_ENABLED` y registrando los componentes en `HealthCheckPort` para `/health/ready`.

### Entrega `0.4.1` — Rauthy (OIDC/JWKS) + Ktor SSE en Tiempo Real
*Objetivo:* delegar autenticación a Rauthy (`RS256` + JWKS) y habilitar streaming SSE multi-réplica ([ADR-003](adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md)).

- **Contratos (`:contracts`):**
  - Extender `JwtConfig` (o sealed `JwtVerificationMode`: `Hmac256` vs `Jwks(jwksUrl, issuer, audience, cacheTtlSeconds)`) en `ConfigContracts.kt`.
  - Mantener `TokenService` y `AuthenticatedPrincipalPayload` agnósticos de Auth0/JWKS.
- **Dominio:**
  - Validación de pertenencia a sala (`MemberRepository`) y control de cursor `sequenceNumber` / `Last-Event-ID` para emitir `RoomEvent.ResyncRequired` cuando el cliente quede desfasado.
- **Implementaciones (`infrastructure/` + `di/` + `routes/`):**
  - `JwtVerifierProvider` dual (`HMAC256` para tests/local offline; `JWKS` remoto con caché y rotación sin reinicio para `staging`/`production`).
  - Ruta SSE `GET /v1/rooms/{roomId}/stream` (`ApiRoutes.ROOM_STREAM`) sobre Ktor `SSE` plugin consumiendo `RoomEventBroadcaster.subscribe(roomId)`, emitiendo `RoomEvent.Heartbeat` periódico y cerrando limpiamente al desconectar.
  - Documentar/validar archivo aislado `dynamic/miscompras-middlewares.yml` para Traefik en Dokploy (sin tocar `dynamic/dokploy.yml`).

### Entrega `0.4.2` — API REST Completa + Suite Testcontainers End-to-End
*Objetivo:* exponer todos los endpoints REST Zero-Knowledge sobre los servicios de dominio de `0.3.2`–`0.3.4` y validar el sistema completo con contenedores reales.

- **Contratos (`:contracts`):**
  - Verificar cobertura completa de rutas en `ApiRoutes` y contratos de `DomainServices.kt` / `DomainRepositories.kt` tras el bump de Core previo a `0.4.2`.
- **Dominio:**
  - Casos de uso completos para salas, miembros, invitaciones (`AUTH_STRICT`), tarjetas, decision pings, timeline/snapshot/reconciliación offline, media upload/download opaco y checkout/liquidaciones.
- **Implementaciones (`routes/` + `plugins/` + `integrationTest/`):**
  - Rutas REST Ktor en `/v1/...` con `authenticate`, `RateLimit` por `userId`, middleware de idempotencia (`Idempotency-Key`), validación `EnvelopePolicyValidator` y `StatusPages`.
  - Suite `integrationTest` con **Testcontainers** (**PostgreSQL + Valkey**) y **Turso/SQLite**, verificando flujos E2E HTTP + SSE + idempotencia concurrente + rate limit distribuido.

---

## 3. Definition of Done (DoD) Verificable

| Entrega | Criterios obligatorios de aceptación |
| :--- | :--- |
| **`0.4.0`** | 1. `miscompras-shared-core:0.4.0` publicado en GitHub Packages y consumido sin `-PuseLocalCore=true`.<br>2. `./gradlew ktlintCheck test koverVerify` en verde (`>= 80%`) con `REDIS_ENABLED=false` (`InMemory`).<br>3. `./gradlew integrationTest` en verde con Testcontainers **Valkey** verificando `SET NX EX`, `409` conflicto `SHA-256`, `409` `IN_PROGRESS` + `Retry-After`, borrado en `5xx`, Pub/Sub con conexión dedicada y `/health/ready`.<br>4. Koin `verify()` en verde. |
| **`0.4.1`** | 1. `JwtVerifierProvider` probado en ambos modos (`HMAC256` y `JWKS` simulado con rotación de `kid`).<br>2. Tests `testApplication` + `ktor-client-sse` verificando autenticación JWT, aislamiento por sala (anti-IDOR), `Heartbeat` y fan-out de `RoomEventEnvelope` entre suscriptores.<br>3. `./gradlew ktlintCheck test integrationTest koverVerify` en verde (`>= 80%`). |
| **`0.4.2`** | 1. 100% de las rutas REST de `ApiRoutes` implementadas con JWT, rate limiting en Capa 2 (`Valkey`) e idempotencia en mutaciones.<br>2. Cero fugas Zero-Knowledge en logs o `ApiErrorResponse`.<br>3. Suite completa `./gradlew check` (unit + `integrationTest` PostgreSQL/Valkey + SQLite + `ktlintCheck` + `koverVerify >= 80%`) en verde. |
