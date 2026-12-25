# ADR-002: Estado Distribuido y Pub/Sub con Valkey para BFF 100% Stateless

- **Estado:** Aprobado para Fase 3 (`0.4.0`+)
- **Fecha:** 2026-12-25
- **Contexto del proyecto:** `miscompras-backend-srv` (Kotlin `2.5.0`, Java `21`, Ktor `3.6.3` CIO, Koin `4.2.2`, Lettuce `7.9.0.RELEASE`)

---

## 1. Contexto y Motivación

Hasta la Fase 2 (`0.3.4`), la infraestructura de caché, idempotencia y difusión de eventos en tiempo real se ha mantenido desacoplada detrás de puertos puros en `:contracts` (`CacheStore`, `IdempotencyStore`, `RoomEventBroadcaster`), pero el despliegue escalable en **Dokploy** requiere múltiples réplicas del BFF sin afinidad de sesión (*sticky sessions*).

Mantener estado en la memoria de la JVM (mapas concurrentes locales para caché, registros de idempotencia, contadores de rate limit o canales en memoria para SSE) rompe el escalado horizontal:
- Un reintento HTTP con `Idempotency-Key` que aterriza en una réplica distinta duplicaría mutaciones.
- Los contadores de rate limit por instancia permiten multiplicar la cuota efectiva por el número de réplicas.
- Un evento publicado en la réplica A no llegaría a los clientes SSE conectados a la réplica B.

Por ello, en Fase 3 (`0.4.0`) se elimina todo estado mutable en memoria de la JVM en entornos distribuidos, convirtiendo `miscompras-backend-srv` en un **BFF 100% stateless**.

---

## 2. Decisión Arquitectónica

Adoptar **Valkey** (fork abierto bajo licencia BSD-3-Clause respaldado por la Linux Foundation, 100% compatible con el protocolo **RESP** y **Lettuce `7.9.0.RELEASE`**) en lugar de Redis 8 propietario, detrás de los puertos existentes en `:contracts`:

1. **`CacheStore` (`contracts/.../cache/CacheContracts.kt`):**
   - Implementación `DefaultValkeyCacheStore` (sobre `StatefulRedisConnection<String, String>`) para caché con TTL positivo obligatorio (`CacheEntryOptions.ttl`) de lecturas opacas y metadatos no sensibles.
2. **`IdempotencyStore` (`contracts/.../domain/IdempotencyContracts.kt`):**
   - Implementación `DefaultValkeyIdempotencyStore` con protocolo atómico **`SET key value NX EX`** para reservar la llave antes de ejecutar la mutación.
   - **Namespace anti-colisión y anti-IDOR:** clave con scope estricto `mc:{env}:idem:{userId}:{idempotencyKey}` (evita que un usuario colisione o acceda al recibo de idempotencia de otro usuario).
   - **Validación de payload (`SHA-256`):** se almacena el hash `SHA-256` del request body (y `routeKey`). Si la llave ya existe con distinto hash, responde **`409 Conflict`** (`ApiErrorCode.IDEMPOTENCY_CONFLICT`).
   - **Estado `IN_PROGRESS`:** si la llave está reservada por una petición concurrente aún en vuelo, responde **`409 Conflict`** con header `Retry-After` y código de error de idempotencia en progreso (ver auditoría Shared-Core First en [`PHASE_3_STATELESS_BFF_PLAN.md`](../PHASE_3_STATELESS_BFF_PLAN.md)).
   - **Limpieza en errores `5xx`:** si la ejecución falla con error transitorio de servidor (`5xx`), la llave se elimina (`DEL`) inmediatamente para permitir reintentos legítimos del cliente con la misma `Idempotency-Key`.
3. **`RoomEventBroadcaster` / `RealtimePubSubPort` (`contracts/.../realtime/RealtimeContracts.kt`):**
   - Implementación `DefaultValkeyRealtimeBroadcaster` utilizando una conexión **`StatefulRedisPubSubConnection<String, String>` dedicada**, estrictamente separada de la conexión `StatefulRedisConnection<String, String>` usada para comandos `GET`/`SET`/`DEL`/rate-limit.
   - Razón técnica: en RESP, una conexión en modo `SUBSCRIBE` queda bloqueada para comandos ordinarios; separar ambas conexiones en `CacheAndRealtimeModule.kt` evita bloqueos y corrupción de protocolo.
   - Canales tipados vía `BroadcastChannel.Room(roomId)` (`room:{roomId}:events`) y `BroadcastChannel.System` (`system:events`) serializados con `createCoreJson()`.
4. **Rate Limiting distribuido por `userId`:**
   - Contadores distribuidos en Valkey por `userId` autenticado y categoría de ruta (`API`, `AUTH_STRICT`, `MUTATIONS`), complementando el rate limit por IP en el borde Traefik ([ADR-003](ADR-003-rauthy-oidc-jwks-and-traefik-edge.md)).

---

## 3. Fallback de Desarrollo y Tests

Para mantener el ciclo de retroalimentación rápido sin requerir Docker en pruebas unitarias ni en desarrollo offline:

- **Modo `REDIS_ENABLED=false` (o `CacheEngineConfig.InMemory`):**
  - Koin (`CacheAndRealtimeModule.kt`) enlaza adaptadores **`InMemory` thread-safe** (`ConcurrentHashMap` / `MutableSharedFlow`) para `CacheStore`, `IdempotencyStore`, `RoomEventBroadcaster` y rate limiter.
  - Garantiza ejecución de tests unitarios en milisegundos sin dependencias externas.
- **Pruebas de Integración reales (`integrationTest`):**
  - Uso obligatorio de **Testcontainers** levantando un contenedor real de **Valkey** (`valkey/valkey:8-alpine` o equivalente) para verificar atomicidad de `SET NX EX`, expiración TTL, concurrencia `IN_PROGRESS`, limpieza en `5xx`, fan-out Pub/Sub entre dos suscriptores y `ping()` en `/health/ready`.

---

## 4. Trade-offs y Seguridad Zero-Knowledge

### 4.1 Sin dependencia de módulos propietarios de Redis 8
- El backend es un relé **Zero-Knowledge E2EE** (`GEMINI.md` §2): **nunca** indexa, busca ni consulta campos internos de `EncryptedEnvelope`.
- Por lo tanto, módulos propietarios o de búsqueda/JSON de Redis 8 (RediSearch, RedisJSON) son innecesarios. Valkey cubre el 100% de los comandos requeridos (`GET`, `SET NX EX`, `DEL`, `INCR`/`EXPIRE` o Lua atómico, `PUBLISH`/`SUBSCRIBE`, `PING`) bajo licencia libre Apache/BSD.

### 4.2 Higiene Zero-Knowledge en Valkey
- **Prohibido** almacenar texto plano sensible de usuario, PII, secretos de entorno ni tokens JWT completos (`Authorization`) en Valkey.
- En idempotencia, solo se persiste el hash `SHA-256` del cuerpo de petición, el `status` HTTP y el JSON de respuesta opaco (que a su vez solo contiene DTOs/envelopes cifrados).
- Las claves siguen el prefijo determinista `mc:{env}:...` para aislar entornos si comparten infraestructura en `local`/`dev`.

### 4.3 Observabilidad y Probes (`/health/live` vs `/health/ready`)
- **`GET /health/live`:** verifica exclusivamente que el proceso JVM/Ktor CIO está vivo (`200 OK`). **No** consulta Valkey ni la base de datos, evitando reinicios en cascada del contenedor si Valkey sufre un microcorte.
- **`GET /health/ready`:** invoca `HealthCheckPort.checkReadiness()`, que evalúa `CacheStore.checkHealth()` y `RoomEventBroadcaster.checkHealth()` (mediante `PING` con timeout acotado) junto con `DatabaseProvider`. Si Valkey no responde, `/health/ready` reporta `503 Service Unavailable` para que Traefik/Dokploy retire la réplica del balanceo sin matarla.

---

## 5. Consecuencias

### Positivas
- Escalado horizontal limpio en Dokploy con múltiples réplicas stateless del BFF.
- Idempotencia atómica resistente a condiciones de carrera entre peticiones concurrentes.
- Fan-out SSE consistente entre todas las réplicas del backend.
- Cero riesgo de cambios de licencia restrictivos respecto a Redis 8.

### Costos / Mitigaciones
- Dependencia operativa de Valkey en `staging` y `production` para `readiness`, mitigada con despliegue gestionado en Dokploy, timeouts cortos en Lettuce y fallback `InMemory` explícito en desarrollo local/unit tests.
- Mantenimiento de dos conexiones Lettuce (`StatefulRedisConnection` + `StatefulRedisPubSubConnection`), encapsulado únicamente en `CacheAndRealtimeModule.kt` y cerrado limpiamente en `AutoCloseable`.
