# Guía Formal de Smoke Test Local (`Docker Desktop + PostgreSQL 17 + Valkey 9.2.2 + Postman`)

Esta guía define el checklist reproducible **Pass/Fail** para validar `miscompras-backend-srv` (`0.6.x`) sobre el stack local en Docker Desktop antes de abrir o promover un PR hacia `develop`.

---

## 1. Precondiciones

1. **Archivo `.env` válido** creado desde [`.env.example`](../../.env.example):
   - Credenciales de GitHub Packages (`GPR_OWNER=linkfalcon0921`, `GPR_USER`, `GPR_KEY`).
   - `DATABASE_ENGINE=POSTGRESQL`, `REDIS_ENABLED=true`, `JWT_MODE=hmac`.
   - Puerto configurable en `PORT` (ej. `8080` por defecto o `7777` si `8080` está ocupado).
2. **Stack arriba y saludable en Docker Desktop:**
   ```bash
   DOCKER_BUILDKIT=1 docker compose up --build -d
   docker compose ps
   ```
   **Criterio:** `postgres`, `valkey` y `app` deben reportar estado **`healthy`**.
3. **Postman importado y sincronizado:**
   - Importa [`docs/postman/miscompras-backend-0.6.1.postman_collection.json`](../postman/miscompras-backend-0.6.1.postman_collection.json).
   - Importa [`docs/postman/miscompras-local.postman_environment.json`](../postman/miscompras-local.postman_environment.json) y selecciónalo como entorno activo.
   - Verifica que estas 4 variables del entorno coincidan exactamente con tu `.env`:
     - `baseUrl` (ej. `http://localhost:8080` o `http://localhost:7777`)
     - `jwtIssuer` (ej. `http://localhost:8080`, igual a `JWT_ISSUER` en `.env`)
     - `jwtAudience` (ej. `miscompras-clients`, igual a `JWT_AUDIENCE` en `.env`)
     - `jwtSecret` (mínimo 32 bytes, igual a `JWT_SECRET` en `.env`)
   - *(El Pre-request Script de la colección firma automáticamente `{{accessToken}}` para `{{ownerUserId}}` y `{{memberAccessToken}}` para `{{memberUserId}}` con `HS256`, `sub`, `iss`, `aud`, `jti`, `typ="access"`, `iat`, `nbf`, `exp`.)*

---

## 2. Checklist de Smoke Test (Pass / Fail)

### 2.1 Salud del servicio (`00 - Health`)
- [ ] **`GET {{baseUrl}}/health/live`**: responde **`200 OK`** con `{"status":"UP"}`.
- [ ] **`GET {{baseUrl}}/health/ready`**: responde **`200 OK`** confirmando conectividad con **PostgreSQL 17** y **Valkey 9.2.2**.
- **Pass:** ambos en `200 OK`. **Fail:** cualquier `503` o timeout.

### 2.2 Autenticación JWT (`HMAC256`) y rechazo `401`
- [ ] Ejecutar una ruta protegida (ej. `GET {{baseUrl}}/v1/rooms`) **sin** header `Authorization` → **`401 Unauthorized`** con `ApiErrorResponse` (`UNAUTHORIZED`).
- [ ] Alterar temporalmente `jwtSecret` o `jwtAudience` en Postman y reintentar → **`401 Unauthorized`** sin filtrar detalles de firma ni stack traces.
- [ ] Restaurar valores válidos y reintentar → **`200 OK`**.
- **Pass:** `401` en los dos casos negativos y `200` con JWT válido. **Fail:** acceso permitido o `500`.

### 2.3 Idempotencia HTTP y liberación tras `4xx`
- [ ] **`POST {{baseUrl}}/v1/rooms`** con `Idempotency-Key` fijo (ej. `smoke-room-001`) → **`201 Created`** (guardar `roomId` y `roomVersion=1`).
- [ ] **Replay exacto:** repetir la misma petición con el mismo `Idempotency-Key` y mismo body → **`201 Created`**, mismo `room.id` y header **`X-Idempotency-Replayed: true`**.
- [ ] **Conflicto de payload:** repetir el mismo `Idempotency-Key` cambiando el body → **`409 Conflict`** (`IDEMPOTENCY_CONFLICT`).
- [ ] **Conflicto de query param en `DELETE`:** ejecutar `DELETE {{baseUrl}}/v1/rooms/{{roomId}}?expectedVersion=1` con un `Idempotency-Key` fijo (`smoke-del-001`) → **`200 OK`**; repetir con el mismo `Idempotency-Key` cambiando a `?expectedVersion=2` → **`409 Conflict`** (`IDEMPOTENCY_CONFLICT`).
- [ ] **Liberación tras `4xx`:** enviar `PATCH {{baseUrl}}/v1/rooms/{{roomId}}` con `expectedVersion: 999` y clave `smoke-4xx-001` → **`409 Conflict`** (`OPTIMISTIC_LOCK_CONFLICT`) o `422`; corregir `expectedVersion` y reenviar con la **misma** clave `smoke-4xx-001` → **`200 OK`** (demuestra que el lock fue liberado).
- **Pass:** los 5 pasos cumplen el código HTTP y header exactos. **Fail:** clave atascada en `409 IDEMPOTENCY_IN_PROGRESS` o replay falso en `DELETE`.

### 2.4 Zero-Knowledge y TTL corto (`<= 90s`) en Invitaciones
- [ ] Ejecutar **`POST {{baseUrl}}/v1/rooms/{{roomId}}/invites`** con `Idempotency-Key: smoke-invite-001` → **`201 Created`** devolviendo `invite` + `rawToken`.
- [ ] Verificar inmediatamente en Valkey que la llave de idempotencia tiene **TTL `<= 90` segundos**:
  ```bash
  docker compose exec valkey valkey-cli TTL "mc:local:idem:owner-1:smoke-invite-001"
  ```
- [ ] Verificar en las respuestas JSON de `POST/GET /v1/rooms/{roomId}/invites`, `POST /v1/invites/redeem` y `GET /v1/rooms/{roomId}/members` que **jamás** aparecen `tokenHash` ni `encryptedMemberKey` de terceros.
- **Pass:** TTL en `1..90` y cero campos prohibidos en JSON. **Fail:** TTL cercano a `86400` o fuga de `tokenHash`/`encryptedMemberKey`.

### 2.5 Rate Limiting distribuido (3 buckets)
- [ ] Confirmar en Valkey que se crean contadores separados por bucket (`api-authenticated`, `api-mutations`, `auth-strict`):
  ```bash
  docker compose exec valkey valkey-cli --scan --pattern "mc:local:rl:*"
  ```
- [ ] **Verificación de `AUTH_STRICT` (20 rpm por `userId`):** disparar > 20 peticiones en menos de 1 minuto contra `POST {{baseUrl}}/v1/invites/redeem` autenticado como `member-2` → la petición 21 devuelve **`429 Too Many Requests`** (`RATE_LIMIT_EXCEEDED`) + header **`Retry-After`**, mientras `GET /v1/rooms` (`API_AUTHENTICATED`, 120 rpm) y `POST /v1/rooms` (`API_MUTATIONS`, 60 rpm) siguen operando en sus buckets independientes.
- **Pass:** `429` + `Retry-After` en el límite de `AUTH_STRICT` sin afectar otros buckets ni `/health/*`. **Fail:** sin límite o bloqueo cruzado entre buckets.

### 2.6 Streaming en Tiempo Real (SSE vía Valkey Pub/Sub)
- [ ] En una pestaña de Postman (o `curl -N`), abrir **`GET {{baseUrl}}/v1/rooms/{{roomId}}/stream`** con `Authorization: Bearer {{memberAccessToken}}`.
- [ ] Confirmar conexión `200 OK` (`text/event-stream`) y recepción de `event: heartbeat` cada `SSE_HEARTBEAT_INTERVAL_SECONDS` (25s por defecto).
- [ ] En otra pestaña de Postman, ejecutar **`POST {{baseUrl}}/v1/rooms/{{roomId}}/cards`** con `Authorization: Bearer {{accessToken}}` → **`201 Created`**.
- [ ] Confirmar recepción en vivo en el stream del evento **`event: timeline_event`** con `"action":"CARD_CREATED"`.
- **Pass:** `timeline_event` en vivo + `heartbeat` recibidos sin cerrar el stream. **Fail:** timeout, desconexión o error de deserialización en logs de `app`.

---

## 3. Evidencia mínima para adjuntar en PRs locales

Antes de promover una rama hacia `develop`, pega este bloque resumido en la descripción o comentario del PR:

```markdown
### Evidencia de Smoke Test Local (`0.6.x`)
- **Stack:** Docker Desktop (`compose.yml`: `postgres:17-alpine`, `valkey/valkey:9.2.2-alpine`, `app` healthy en `PORT=<8080|7777>`)
- **Health (`/health/live`, `/health/ready`):** PASS (`200 OK`)
- **JWT `401` + Auth válida:** PASS
- **Idempotencia (replay `X-Idempotency-Replayed: true`, body `409`, `DELETE` query `409`, release `4xx`):** PASS
- **Zero-Knowledge + Invite TTL (`valkey-cli TTL <= 90s`):** PASS (`TTL=<N>s`, cero `tokenHash`/`encryptedMemberKey`)
- **Rate Limiting (`120`/`60`/`20` rpm + `429` + `Retry-After`):** PASS
- **SSE en vivo (`timeline_event` + `heartbeat`):** PASS
- **Suites Gradle:** `./gradlew ktlintCheck test :contracts:koverVerify compileKotlin` + `./gradlew integrationTest` → `BUILD SUCCESSFUL`
```
