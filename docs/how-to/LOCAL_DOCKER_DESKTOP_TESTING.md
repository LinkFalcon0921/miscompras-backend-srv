# Guía Paso a Paso: Levantar y Probar `miscompras-backend-srv 0.6.0` en Docker Desktop

Esta guía está diseñada de forma **100% lineal** (de arriba hacia abajo) para que cualquier persona —técnica o no técnica— pueda levantar el backend `0.6.0`, correr las pruebas automáticas y verificar la API REST + tiempo real (SSE) en su propia computadora sin adivinar variables ni comandos.

---

## Paso 1 — Verificar prerrequisitos

Antes de empezar, confirma que tienes estas 4 cosas listas:

1. **Docker Desktop instalado y abierto:**
   - Abre la aplicación **Docker Desktop** y espera a que el indicador inferior izquierdo diga **Engine running** (verde).
   - Comprueba en tu terminal:
     ```bash
     docker --version
     docker compose version
     ```
2. **Java JDK 21 instalado** (solo necesario si vas a correr Gradle o el servidor fuera de Docker):
   ```bash
   java -version
   ```
3. **Token de GitHub Packages (`GPR_KEY`)** para descargar la librería compartida `com.miscompras.core:0.6.0`:
   - Entra a GitHub → **Settings** → **Developer settings** → **Personal access tokens** → **Tokens (classic)**.
   - Crea un token marcando únicamente el permiso **`read:packages`**.
   - Guarda tu usuario de GitHub (`GPR_USER`) y ese token (`GPR_KEY`).
4. **Crea tu archivo `.env` local a partir de la plantilla:**
   - En macOS / Linux / Git Bash:
     ```bash
     cp .env.example .env
     ```
   - En Windows PowerShell:
     ```powershell
     Copy-Item .env.example .env
     ```
   - Abre el archivo `.env` recién creado y reemplaza únicamente estas dos líneas con tus datos de GitHub:
     ```dotenv
     GPR_USER=tu-usuario-github
     GPR_KEY=ghp_tu_token_con_read_packages
     ```
   - *(El archivo `.env` está protegido por `.gitignore`, así que tus credenciales nunca se subirán a Git).*

---

## Paso 2 — Elegir cómo levantar el proyecto (Modo A o Modo B)

Elige **solo uno** de los dos modos según lo que quieras hacer:

### Modo A — Recomendado para desarrollo (Solo PostgreSQL 17 + Valkey 9.2.2 en Docker, Ktor en tu IDE/Gradle)

En este modo, Docker corre la base de datos y Valkey, y el servidor Ktor corre directamente en tu PC (más rápido para depurar y ver logs al instante).

1. **Levanta solo PostgreSQL y Valkey en Docker Desktop:**
   ```bash
   docker compose up -d postgres valkey
   ```
2. **Verifica que ambos contenedores aparezcan `healthy`:**
   ```bash
   docker compose ps
   ```
3. **Asegúrate de que en tu `.env` las direcciones apunten a `localhost`:**
   ```dotenv
   DATABASE_URL=jdbc:postgresql://localhost:5432/miscompras
   REDIS_ENABLED=true
   REDIS_URI=redis://localhost:6379/0
   ```
4. **Arranca el servidor Ktor desde Gradle** (o ejecuta `ApplicationKt` desde IntelliJ IDEA cargando `.env`):
   - En macOS / Linux:
     ```bash
     ./gradlew run
     ```
   - En Windows PowerShell:
     ```powershell
     .\gradlew.bat run
     ```

### Modo B — Stack completo en Docker Desktop (Ktor + PostgreSQL 17 + Valkey 9.2.2 juntos)

En este modo no necesitas ejecutar Gradle manualmente: Docker construye y levanta los 3 contenedores conectados entre sí en la red auto-creable `${COMPOSE_PROJECT_NAME:-miscompras}-net` usando sus nombres internos (`postgres` y `valkey`), con volumen de nombre fijo solo para PostgreSQL (`${COMPOSE_PROJECT_NAME:-miscompras}-postgres-data`; Valkey es efímero según ADR-002).

1. **Construye y levanta todo el stack usando BuildKit** (empaquetado rápido multi-stage con `installDist` y capas separadas `libs-deps` / `libs-app`):
   - En macOS / Linux / Git Bash:
     ```bash
     DOCKER_BUILDKIT=1 docker compose up --build -d
     ```
   - En Windows PowerShell:
     ```powershell
     $env:DOCKER_BUILDKIT=1; docker compose up --build -d
     ```
2. **Verifica que los 3 servicios estén encendidos y saludables (`healthy`):**
   ```bash
   docker compose ps
   ```
   *(Nota: dentro de `compose.yml`, el contenedor `app` (`miscompras-bff-app`) apunta automáticamente a `jdbc:postgresql://postgres:5432/miscompras` y `REDIS_URI=redis://valkey:6379/0` usando la red `${COMPOSE_PROJECT_NAME:-miscompras}-net`).*
3. **Si quieres ver los logs del servidor en vivo o diagnosticar el stack rápidamente:**
   ```bash
   docker compose logs -f app
   docker compose exec valkey valkey-cli ping
   docker compose exec postgres pg_isready -U miscompras -d miscompras
   ```

> **Puerto personalizado (ej. `7777` en lugar de `8080`):** si `8080` ya está ocupado en tu PC, define `PORT=7777` en tu `.env`. `compose.yml` mapea dinámicamente `${PORT:-8080}:${PORT:-8080}` y el `HEALTHCHECK` consulta `http://127.0.0.1:${PORT:-8080}/health/live`. Recuerda actualizar también `baseUrl` en Postman (`http://localhost:7777`).

> **Pruebas con Postman (alternativa visual a `curl`):** puedes importar [`docs/postman/miscompras-backend-0.6.1.postman_collection.json`](../postman/miscompras-backend-0.6.1.postman_collection.json) y [`docs/postman/miscompras-local.postman_environment.json`](../postman/miscompras-local.postman_environment.json) (sincronizando `baseUrl`, `jwtIssuer`, `jwtAudience` y `jwtSecret` con tu `.env`), y seguir el checklist formal Pass/Fail en [`docs/testing/SMOKE_TEST_GUIDE.md`](../testing/SMOKE_TEST_GUIDE.md).

> **Logging local vs JSON (`logback.xml` vs `logback-prod.xml`):** actualmente `src/main/resources/logback.xml` emite texto legible en `STDOUT` (respetando `LOG_LEVEL=DEBUG`). En el corte `0.6.3` se añadirá `logback-prod.xml` (JSON estructurado sin `<if>`), que podrá activarse también en local con `LOG_LEVEL=DEBUG` pasando `-Dlogback.configurationFile=logback-prod.xml` dentro de `JAVA_OPTS` para inspeccionar logs JSON en Docker Desktop.

> **Nota para producción con Supabase Transaction Pooler:** cuando conectes `DATABASE_URL` al Transaction Pooler de Supabase (PgBouncer en modo transaction), añade `?prepareThreshold=0` al final de la URL JDBC (ej. `jdbc:postgresql://<pooler-host>:6543/postgres?prepareThreshold=0`) para evitar colisiones de prepared statements entre conexiones multiplexadas.

> **Ajuste de memoria (`JAVA_OPTS`) en Dokploy o local:** la imagen trae por defecto `JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"` (optimizado para `< 150 MB RAM`). Si necesitas ajustarlo en Dokploy o en tu `.env`, basta con sobreescribir la variable de entorno `JAVA_OPTS` sin reconstruir la imagen.

> Para detener los contenedores al terminar tus pruebas: `docker compose down` (o `docker compose down -v` si además quieres borrar los volúmenes locales).

---

## Paso 3 — Correr las pruebas automatizadas

El proyecto separa las pruebas **offline** (rápidas, sin Docker) de las pruebas de **integración real** (con Docker Desktop + Testcontainers):

| Qué quieres probar | Comando (Linux/macOS) | Comando (Windows PowerShell) | ¿Requiere Docker? |
| :--- | :--- | :--- | :---: |
| **Verificación offline completa** (estilo `ktlint`, 49 tests unitarios/rutas y cobertura de `:contracts`) | `./gradlew ktlintCheck test :contracts:koverVerify compileKotlin` | `.\gradlew.bat ktlintCheck test :contracts:koverVerify compileKotlin` | **No** |
| **Check estándar offline** (desacoplado de Docker) | `./gradlew check` | `.\gradlew.bat check` | **No** |
| **Integración real con Testcontainers** (levanta contenedores efímeros `postgres:17-alpine` y `valkey/valkey:9.2.2-alpine`, prueba scripts Lua, concurrencia y flujo REST → Pub/Sub → SSE) | `./gradlew integrationTest` | `.\gradlew.bat integrationTest` | **Sí** |

> **Qué esperar:** Cuando veas `BUILD SUCCESSFUL`, todas las pruebas pasaron. En `./gradlew integrationTest`, la primera ejecución puede tardar 1–2 minutos mientras Docker descarga las imágenes `postgres:17-alpine` y `valkey/valkey:9.2.2-alpine`.

---

## Paso 4 — Verificar que el servidor responde (`/health/live` y `/health/ready`)

Con el servidor encendido (Modo A o Modo B), abre una terminal y ejecuta:

```bash
curl -i http://localhost:8080/health/live
curl -i http://localhost:8080/health/ready
```

**Resultado esperado:**
- Ambos comandos devuelven **`HTTP/1.1 200 OK`**.
- `/health/ready` confirma que tanto **PostgreSQL 17** como **Valkey 9.2.2** están conectados y respondiendo.

---

## Paso 5 — Generar tokens JWT locales (`HMAC256`) para probar a mano

En local (`JWT_MODE=hmac`), el servidor valida que cada petición protegida lleve un token JWT firmado con `JWT_SECRET` y los claims exactos: `sub`, `iss`, `aud`, `jti`, `typ: "access"`, `iat` y `exp`.

Usa cualquiera de estos dos bloques (copia y pega) para generar dos usuarios de prueba: **`owner-1`** (creador de la sala) y **`member-2`** (invitado).

### Opción 1 — Windows PowerShell (sin instalar nada adicional)

```powershell
function New-LocalJwt([string]$UserId) {
    $secret = "change-me-local-development-secret-min-32-chars"
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $header = '{"alg":"HS256","typ":"JWT"}'
    $payload = "{`"sub`":`"$UserId`",`"iss`":`"http://localhost:8080`",`"aud`":`"miscompras-clients`",`"jti`":`"$([guid]::NewGuid())`",`"typ`":`"access`",`"iat`":$now,`"exp`":$($now + 3600)}"
    $b64 = { param([byte[]]$b) [Convert]::ToBase64String($b).TrimEnd('=').Replace('+','-').Replace('/','_') }
    $h = & $b64 ([Text.Encoding]::UTF8.GetBytes($header))
    $p = & $b64 ([Text.Encoding]::UTF8.GetBytes($payload))
    $hmac = [Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($secret))
    $sig = & $b64 ($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes("$h.$p")))
    return "$h.$p.$sig"
}

$OWNER_TOKEN = New-LocalJwt "owner-1"
$MEMBER_TOKEN = New-LocalJwt "member-2"
Write-Host "OWNER_TOKEN=$OWNER_TOKEN"
Write-Host "MEMBER_TOKEN=$MEMBER_TOKEN"
```

### Opción 2 — macOS / Linux / Git Bash (usando `python3`)

```bash
gen_jwt() {
  python3 - "$1" <<'PY'
import base64, hashlib, hmac, json, sys, time, uuid
secret = b"change-me-local-development-secret-min-32-chars"
now = int(time.time())
b64 = lambda b: base64.urlsafe_b64encode(b).rstrip(b"=").decode()
h = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
p = b64(json.dumps({
    "sub": sys.argv[1],
    "iss": "http://localhost:8080",
    "aud": "miscompras-clients",
    "jti": str(uuid.uuid4()),
    "typ": "access",
    "iat": now,
    "exp": now + 3600,
}, separators=(",", ":")).encode())
sig = b64(hmac.new(secret, f"{h}.{p}".encode(), hashlib.sha256).digest())
print(f"{h}.{p}.{sig}")
PY
}

export OWNER_TOKEN=$(gen_jwt "owner-1")
export MEMBER_TOKEN=$(gen_jwt "member-2")
```

*(Si cambiaste `JWT_SECRET`, `JWT_ISSUER` o `JWT_AUDIENCE` en tu `.env`, actualiza esos 3 valores en el script).*

---

## Paso 6 — Recorrido de humo (Smoke Test con `curl`) sobre REST + SSE

Ejecuta estos 7 pasos en orden. Cada comando indica qué respuesta confirma que todo funciona.

### 6.1 Crear una sala (`POST /v1/rooms`) y probar replay idempotente

```bash
curl -i -X POST http://localhost:8080/v1/rooms \
  -H "Authorization: Bearer $OWNER_TOKEN" \
  -H "Idempotency-Key: smoke-room-1" \
  -H "Content-Type: application/json" \
  -d '{
    "lifecycleMode": "PERMANENT",
    "encryptedMetadata": {
      "keyVersion": 1,
      "algorithm": "AES-256-GCM",
      "nonce": "bm9uY2Utcm9vbS0x",
      "ciphertext": "Y2lwaGVyLXJvb20tMQ==",
      "byteLength": 32,
      "schemaVersion": 1
    },
    "ownerEncryptedMemberKey": "enc-owner-key-demo"
  }'
```

- **Qué debes ver:** `HTTP/1.1 201 Created` con el JSON de la sala. Copia el valor de `room.id` (lo llamaremos `<ROOM_ID>`).
- **Prueba de idempotencia:** vuelve a ejecutar **exactamente el mismo comando** con el mismo `Idempotency-Key: smoke-room-1`.
  - **Qué debes ver:** `HTTP/1.1 201 Created`, el **mismo** `room.id` y el header **`X-Idempotency-Replayed: true`**.

### 6.2 Crear una invitación (`POST /v1/rooms/{roomId}/invites`)

```bash
curl -i -X POST http://localhost:8080/v1/rooms/<ROOM_ID>/invites \
  -H "Authorization: Bearer $OWNER_TOKEN" \
  -H "Idempotency-Key: smoke-invite-1" \
  -H "Content-Type: application/json" \
  -d '{"maxUses": 2, "ttlSeconds": 3600}'
```

- **Qué debes ver:** `HTTP/1.1 201 Created` con `invite` (sin `tokenHash`) y `rawToken` (copia su valor como `<RAW_TOKEN>`).
- **Nota Zero-Knowledge:** el replay idempotente de este endpoint usa un **TTL corto de 90 segundos** en Valkey para cubrir reintentos inmediatos de red sin retener `rawToken` en texto plano durante 24 horas.

### 6.3 Canjear la invitación como `member-2` (`POST /v1/invites/redeem`)

```bash
curl -i -X POST http://localhost:8080/v1/invites/redeem \
  -H "Authorization: Bearer $MEMBER_TOKEN" \
  -H "Idempotency-Key: smoke-redeem-1" \
  -H "Content-Type: application/json" \
  -d '{
    "rawToken": "<RAW_TOKEN>",
    "encryptedMemberKey": "enc-member-2-key-demo",
    "timelineEventPayload": {
      "keyVersion": 1,
      "algorithm": "AES-256-GCM",
      "nonce": "bm9uY2Utam9pbg==",
      "ciphertext": "Y2lwaGVyLWpvaW4=",
      "byteLength": 32,
      "schemaVersion": 1
    }
  }'
```

- **Qué debes ver:** `HTTP/1.1 200 OK` confirmando que `member-2` fue añadido a la sala (sin exponer `encryptedMemberKey` ni `tokenHash`).
- **Nota de seguridad:** este endpoint está protegido por el bucket **`AUTH_STRICT` (20 rpm por `userId`)** para frenar ataques de fuerza bruta sobre `rawToken`.

### 6.4 Abrir el canal en vivo SSE (`GET /v1/rooms/{roomId}/stream`)

Abre una **segunda ventana de terminal** (deja la primera libre) y ejecuta:

```bash
curl -N -H "Authorization: Bearer $MEMBER_TOKEN" \
  http://localhost:8080/v1/rooms/<ROOM_ID>/stream
```

- **Qué debes ver:** la conexión queda abierta en silencio esperando eventos en vivo (y cada 25 segundos imprimirá un evento `event: heartbeat`).

### 6.5 Crear una tarjeta (`POST /v1/rooms/{roomId}/cards`) y verla llegar al SSE

En tu **primera terminal**, crea una tarjeta en la sala:

```bash
curl -i -X POST http://localhost:8080/v1/rooms/<ROOM_ID>/cards \
  -H "Authorization: Bearer $OWNER_TOKEN" \
  -H "Idempotency-Key: smoke-card-1" \
  -H "Content-Type: application/json" \
  -d '{
    "encryptedEnvelope": {
      "keyVersion": 1,
      "algorithm": "AES-256-GCM",
      "nonce": "bm9uY2UtY2FyZC0x",
      "ciphertext": "Y2lwaGVyLWNhcmQtMQ==",
      "byteLength": 32,
      "schemaVersion": 1
    }
  }'
```

- **Qué debes ver en la Terminal 1:** `HTTP/1.1 201 Created` con `card.id` (guárdalo como `<CARD_ID>`) y `version: 1`.
- **Qué debes ver al instante en la Terminal 2 (SSE):** un evento `event: timeline_event` con `"action":"CARD_CREATED"` viajando vía Valkey Pub/Sub.

### 6.6 Consultar el historial ordenado (`GET /v1/rooms/{roomId}/timeline`)

```bash
curl -i -H "Authorization: Bearer $MEMBER_TOKEN" \
  "http://localhost:8080/v1/rooms/<ROOM_ID>/timeline?afterSequence=0&limit=20"
```

- **Qué debes ver:** `HTTP/1.1 200 OK` con los eventos numerados secuencialmente (`sequenceNumber`: `1`, `2`, `3`...).

### 6.7 Borrar la tarjeta con control de versión (`DELETE` + `?expectedVersion=1`)

```bash
curl -i -X DELETE "http://localhost:8080/v1/rooms/<ROOM_ID>/cards/<CARD_ID>?expectedVersion=1" \
  -H "Authorization: Bearer $OWNER_TOKEN" \
  -H "Idempotency-Key: smoke-card-del-1"
```

- **Qué debes ver:** `HTTP/1.1 200 OK` con `deletedAtEpochMs` asignado.
- **Prueba extra de seguridad en query params:** si repites esa misma clave `Idempotency-Key: smoke-card-del-1` cambiando `?expectedVersion=2`, el servidor responderá **`409 Conflict` (`IDEMPOTENCY_CONFLICT`)** porque los query params forman parte del hash canónico.

---

## Paso 7 — Catálogo completo de los 25 endpoints de `0.6.0`

Todas las rutas requieren `Authorization: Bearer <JWT>`. Las mutaciones (`POST`, `PATCH`, `DELETE`) requieren además `Idempotency-Key`.

| # | Módulo | Método | Ruta exacta (`ApiRoutes`) | Rate Limit | `Idempotency-Key` |
| :-: | :--- | :---: | :--- | :--- | :---: |
| 1 | Rooms | `POST` | `/v1/rooms` | `API_MUTATIONS` (60 rpm) | Sí |
| 2 | Rooms | `GET` | `/v1/rooms` | `API_AUTHENTICATED` (120 rpm) | No |
| 3 | Rooms | `GET` | `/v1/rooms/{roomId}` | `API_AUTHENTICATED` (120 rpm) | No |
| 4 | Rooms | `PATCH` | `/v1/rooms/{roomId}` | `API_MUTATIONS` (60 rpm) | Sí |
| 5 | Rooms | `DELETE` | `/v1/rooms/{roomId}?expectedVersion=N` | `API_MUTATIONS` (60 rpm) | Sí |
| 6 | Rooms | `POST` | `/v1/rooms/{roomId}/restore` | `API_MUTATIONS` (60 rpm) | Sí |
| 7 | Members | `GET` | `/v1/rooms/{roomId}/members` | `API_AUTHENTICATED` (120 rpm) | No |
| 8 | Members | `PATCH` | `/v1/rooms/{roomId}/members/{userId}/roles` | `API_MUTATIONS` (60 rpm) | Sí |
| 9 | Members | `PATCH` | `/v1/rooms/{roomId}/members/{userId}/payment` | `API_MUTATIONS` (60 rpm) | Sí |
| 10 | Members | `DELETE` | `/v1/rooms/{roomId}/members/{userId}` | `API_MUTATIONS` (60 rpm) | Sí (`204`) |
| 11 | Invites | `POST` | `/v1/rooms/{roomId}/invites` | `API_MUTATIONS` (60 rpm) | Sí (TTL `90s`) |
| 12 | Invites | `GET` | `/v1/rooms/{roomId}/invites` | `API_AUTHENTICATED` (120 rpm) | No |
| 13 | Invites | `DELETE` | `/v1/rooms/{roomId}/invites/{inviteId}` | `API_MUTATIONS` (60 rpm) | Sí (`204`) |
| 14 | Invites | `POST` | `/v1/invites/redeem` | `AUTH_STRICT` (20 rpm) | Sí |
| 15 | Cards | `POST` | `/v1/rooms/{roomId}/cards` | `API_MUTATIONS` (60 rpm) | Sí |
| 16 | Cards | `GET` | `/v1/rooms/{roomId}/cards` | `API_AUTHENTICATED` (120 rpm) | No |
| 17 | Cards | `GET` | `/v1/rooms/{roomId}/cards/{cardId}` | `API_AUTHENTICATED` (120 rpm) | No |
| 18 | Cards | `PATCH` | `/v1/rooms/{roomId}/cards/{cardId}` | `API_MUTATIONS` (60 rpm) | Sí |
| 19 | Cards | `DELETE` | `/v1/rooms/{roomId}/cards/{cardId}?expectedVersion=N` | `API_MUTATIONS` (60 rpm) | Sí |
| 20 | Cards | `POST` | `/v1/rooms/{roomId}/cards/{cardId}/restore` | `API_MUTATIONS` (60 rpm) | Sí |
| 21 | Timeline | `GET` | `/v1/rooms/{roomId}/timeline` | `API_AUTHENTICATED` (120 rpm) | No |
| 22 | Settlements | `POST` | `/v1/rooms/{roomId}/settlements` | `API_MUTATIONS` (60 rpm) | Sí |
| 23 | Settlements | `GET` | `/v1/rooms/{roomId}/settlements` | `API_AUTHENTICATED` (120 rpm) | No |
| 24 | Settlements | `GET` | `/v1/rooms/{roomId}/settlements/{settlementId}` | `API_AUTHENTICATED` (120 rpm) | No |
| 25 | Settlements | `PATCH` | `/v1/rooms/{roomId}/settlements/{settlementId}` | `API_MUTATIONS` (60 rpm) | Sí |

*(Además de los 25 endpoints REST, el servicio expone `GET /v1/rooms/{roomId}/stream` en `API_AUTHENTICATED`, `GET /v1/bootstrap/config` en `PUBLIC_BOOTSTRAP`, y los probes `/health/live` y `/health/ready` sin rate limit).*

---

## Paso 8 — Solución de problemas comunes (Troubleshooting)

| Problema | Por qué ocurre | Cómo resolverlo |
| :--- | :--- | :--- |
| **Puerto `5432`, `6379` o `8080` ya ocupado** (`port is already allocated`) | Otro PostgreSQL, Redis/Valkey o servidor web está usando ese puerto en tu PC. | Detén el servicio local conflictivo o cambia `PORT=8081` en `.env`. En Windows puedes ver quién ocupa un puerto con `netstat -ano \| findstr :8080`. |
| **Error de conexión a DB/Valkey (`Connection refused`)** | Mezclaste direcciones de **Modo A** y **Modo B**. | Si Ktor corre en tu PC/IDE (Modo A), usa `localhost` (`jdbc:postgresql://localhost:5432/miscompras` y `redis://localhost:6379/0`). Si Ktor corre dentro de Docker (Modo B), usa los nombres de servicio (`postgres` y `valkey`). |
| **Fallo al descargar `com.miscompras.core:0.6.0` (`401 Unauthorized`)** | Falta `GPR_USER` o `GPR_KEY`, o el token no tiene el permiso `read:packages`. | Revisa `.env` (o `~/.gradle/gradle.properties`) y confirma que `GPR_OWNER=linkfalcon0921`, `GPR_USER` es tu usuario de GitHub y `GPR_KEY` tiene `read:packages`. |
| **`401 Unauthorized` al probar con `curl`** | El JWT expiró, tiene un `iss`/`aud` distinto al `.env` o le falta `typ: "access"`. | Regenera el token con el script del Paso 5 verificando que `JWT_SECRET`, `JWT_ISSUER` y `JWT_AUDIENCE` coincidan exactamente con tu `.env`. |
| **Inspeccionar llaves en Valkey (confirmar Zero-Knowledge)** | Quieres comprobar qué se guarda en Valkey durante tus pruebas. | Ejecuta: `docker exec -it miscompras-valkey valkey-cli --scan --pattern "mc:*"`. Solo verás llaves con prefijo `mc:local:idem:...` y `mc:local:rl:...` (nunca contraseñas, `tokenHash` ni payloads descifrados). |
