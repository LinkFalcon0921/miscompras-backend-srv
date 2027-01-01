# Postman Collection — `miscompras-backend-srv`

Colección y entorno de Postman para probar de extremo a extremo la API REST y los streams SSE de `miscompras-backend-srv`.

## Archivos incluidos

- [miscompras-backend-0.6.1.postman_collection.json](./miscompras-backend-0.6.1.postman_collection.json) — Colección completa de endpoints (`00 - Health` a `07 - SSE Stream`), con script `prerequest` para firma automática de JWTs `HS256` en modo local (`JWT_MODE=hmac`).
- [miscompras-backend-0.6.1-full-flow.postman_collection.json](./miscompras-backend-0.6.1-full-flow.postman_collection.json) — Colección ordenada secuencialmente para ejecutar el **flujo completo E2E** en **Postman Collection Runner** (28 requests, sin bloqueos por streams SSE abiertos ni conflictos de dependencias entre carpetas).
- [miscompras-local.postman_environment.json](./miscompras-local.postman_environment.json) — Entorno local sanitizado (sin secretos precargados).

---

## Cómo importar y configurar

1. En Postman, importa ambos archivos (`Import` → selecciona la colección y el entorno).
2. Selecciona el entorno **MisCompras Backend — Local (0.6.1)** en el selector superior derecho.
3. Configura la variable secreta **`jwtSecret`** (Current Value) con el mismo valor de `JWT_SECRET` definido en tu `.env` local (mínimo **32 bytes**, sin commitear este valor al repositorio).
   - Si `jwtSecret` está vacío o tiene menos de 32 caracteres, el script `prerequest` omitirá la firma automática y mostrará una advertencia en la consola de Postman.
4. Verifica que `baseUrl`, `jwtIssuer` y `jwtAudience` coincidan con tu configuración local (`http://localhost:8080` y `miscompras-clients` por defecto).

> [!NOTE]
> En entornos con `JWT_MODE=jwks` (Rauthy OIDC), desactiva o ignora la firma `HS256` del `prerequest` y pega manualmente los tokens `RS256`/`ES256` emitidos por Rauthy en `accessToken` y `memberAccessToken`.

---

## Variables de entorno

| Variable | Tipo | Descripción |
| :--- | :--- | :--- |
| `baseUrl` | `default` | URL base del servicio (`http://localhost:8080`). |
| `jwtSecret` | `secret` | Secreto `HS256` (>= 32 bytes) para `JWT_MODE=hmac`. Se deja vacío en el archivo versionado. |
| `jwtIssuer` | `default` | Claim `iss` esperado por el BFF (`http://localhost:8080`). |
| `jwtAudience` | `default` | Claim `aud` esperado por el BFF (`miscompras-clients`). |
| `jwtExpirationSeconds` | `default` | TTL en segundos para los JWTs generados (`3600`). |
| `ownerUserId` | `default` | Subject (`sub`) del usuario propietario (`owner-1`). |
| `memberUserId` | `default` | Subject (`sub`) del usuario miembro (`member-2`). |
| `accessToken` | `secret` | JWT generado automáticamente para `ownerUserId`. |
| `memberAccessToken` | `secret` | JWT generado automáticamente para `memberUserId`. |
| `roomId`, `roomVersion` | `default` | ID y versión optimista de la sala activa. |
| `inviteId`, `inviteRawToken` | `default` / `secret` | ID y token en claro de la invitación creada para probar `redeem`. |
| `cardId`, `cardVersion` | `default` | ID y versión optimista de la tarjeta activa. |
| `settlementId`, `settlementVersion` | `default` | ID y versión optimista de la liquidación activa. |
| `lastSequenceNumber` | `default` | Cursor `Last-Event-ID` para reconexión SSE. |

---

## Estructura de la colección

| Carpeta | Endpoints cubiertos | Notas |
| :--- | :--- | :--- |
| `00 - Health` | `GET /health/live`, `GET /health/ready`, `GET /v1/bootstrap/config` | Sondeos de disponibilidad y configuración pública. |
| `01 - Rooms` | `POST`, `GET` (lista y detalle), `PATCH`, `DELETE`, `POST /restore` | Incluye `Idempotency-Key: {{$guid}}` y `expectedVersion` en mutaciones. |
| `02 - Members` | `GET /members`, `PATCH .../roles`, `PATCH .../payment`, `DELETE` | Gestión de roles operativos/permisos y estado de pago. |
| `03 - Invites` | `POST /invites`, `GET /invites`, `POST /v1/invites/redeem`, `DELETE` | `Redeem Invite` usa `memberAccessToken` para simular el ingreso de un segundo usuario. |
| `04 - Cards` | `POST`, `GET` (lista y detalle), `PATCH`, `DELETE`, `POST /restore` | Payloads E2EE ficticios encapsulados en `encrypted_envelope`. |
| `05 - Timeline` | `GET /v1/rooms/{{roomId}}/timeline?afterSequence=0&limit=50` | Paginación por número de secuencia. |
| `06 - Settlements` | `POST`, `GET` (lista y detalle), `PATCH` | Liquidaciones cifradas entre `memberUserId` y `ownerUserId`. |
| `07 - SSE Stream` | `GET /v1/rooms/{{roomId}}/stream`, `GET /api/v1/system/sse-ping` | Streaming en tiempo real con `Accept: text/event-stream` y `Last-Event-ID`. |
