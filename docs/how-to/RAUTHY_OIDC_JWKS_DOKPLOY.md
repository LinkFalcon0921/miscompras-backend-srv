# Guía Operativa: Rauthy OIDC (`RS256` / JWKS) en Dokploy para `miscompras-backend-srv`

Esta guía detalla cómo desplegar y configurar **Rauthy** (Identity Provider OIDC/OAuth 2.1 escrito en Rust, ~35–57 MB RAM) en **Dokploy** detrás de **Traefik**, y conectarlo con `miscompras-backend-srv` (`0.5.0+`) en modo `JWT_MODE=jwks` conforme a [ADR-003](../adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md).

---

## 1. Despliegue de Rauthy en Dokploy (~35–57 MB RAM)

Crea un servicio Docker / Compose en Dokploy usando la imagen oficial `ghcr.io/sebadob/rauthy:latest` (o versión fija en producción).

### Opción A — Hiqlite embebido (staging / nodo único, menor consumo)
- Monta un volumen persistente en `/app/data` para la base de datos Hiqlite.
- Consumo típico en reposo: **~35–50 MB RAM**.

### Opción B — PostgreSQL externo (producción)
- Configura `DATABASE_URL=postgresql://<user>:<pass>@<host>:5432/<rauthy_db>` en el contenedor de Rauthy.
- Permite backups centralizados y alta disponibilidad junto al PostgreSQL de producción.

### Variables mínimas en el contenedor de Rauthy
```env
PUB_URL=auth.miscompras.example.com
LISTEN_SCHEME=http
PROXY_MODE=true
ENC_KEYS=<generar-con-openssl-rand-base64-32>
ENC_KEY_ACTIVE=<id-de-llave-activa>
BOOTSTRAP_ADMIN_EMAIL=admin@miscompras.example.com
```

> **Regla de borde en Dokploy:** Termina TLS en Traefik para `https://auth.miscompras.example.com` y apunta al puerto HTTP interno de Rauthy (`8080`). **Nunca edites `dynamic/dokploy.yml`**; cualquier middleware adicional vive en `dynamic/miscompras-middlewares.yml` y el dashboard de Traefik debe permanecer cerrado.

---

## 2. Configuración Obligatoria del Cliente OIDC en `RS256`

Por defecto, Rauthy firma los JWT con **`EdDSA`**. `miscompras-backend-srv` usa `com.auth0:jwks-rsa:0.24.2`, que valida firmas **`RS256`**. Debes cambiar explícitamente el algoritmo del cliente OIDC:

1. Ingresa al panel de administración de Rauthy (`https://auth.miscompras.example.com/auth/v1/admin`).
2. Crea un nuevo cliente OIDC (ej. `Client ID`: `miscompras-api`, público con PKCE para clientes móviles KMP/web).
3. En la configuración de algoritmos de firma del cliente:
   - **Access Token Alg:** **`RS256`** *(obligatorio — cambiar desde `EdDSA`)*
   - **ID Token Alg:** **`RS256`**
4. Configura los `Redirect URIs` de tus clientes (deep link móvil y origen web) y asegúrate de incluir `miscompras-api` como `audience` (`aud`) del Access Token.
5. Verifica que el endpoint JWKS publique al menos una llave RSA (`"kty": "RSA"`, `"alg": "RS256"`):
   ```bash
   curl -fsSL https://auth.miscompras.example.com/auth/v1/oidc/certs | jq '.keys[] | {kid, kty, alg, use}'
   ```

---

## 3. Passkeys (FIDO2/WebAuthn), Contraseñas y Upstream OIDC (Google / Microsoft)

### Passkeys y Contraseñas
- En **Rauthy → Config / WebAuthn**:
  - Verifica que `RP_ID` coincida con el dominio público (`auth.miscompras.example.com` o dominio raíz compartido).
  - Verifica que `RP_ORIGIN` sea `https://auth.miscompras.example.com`.
  - Habilita registro de **Passkeys (FIDO2/WebAuthn)** para biometría nativa en iOS/Android/Web junto con fallback por contraseña cuando aplique.

### Federación Upstream OIDC (Google y Microsoft/Outlook)
Rauthy soporta proveedores externos sin cambiar el código de `miscompras-backend-srv` (el backend siempre valida únicamente el JWT emitido por Rauthy):

- **Google OIDC:**
  - Issuer: `https://accounts.google.com`
  - Scopes: `openid email profile`
  - Redirect URI en Google Cloud Console: `https://auth.miscompras.example.com/auth/v1/providers/callback`
- **Microsoft / Outlook (Entra ID):**
  - Issuer: `https://login.microsoftonline.com/common/v2.0` (o `<tenant-id>/v2.0`)
  - Scopes: `openid email profile`
  - Redirect URI en Azure Portal: `https://auth.miscompras.example.com/auth/v1/providers/callback`

---

## 4. Variables de Entorno en `miscompras-backend-srv`

Extraídas directamente de `DefaultEnvConfigLoader.kt` (en `APP_ENV=production`, `JWT_MODE=jwks` y `JWT_JWKS_URL` con `https://` son obligatorios *fail-fast*):

| Variable de Entorno | Propiedad `.properties` | Obligatoria en `jwks` | Valor por defecto / Ejemplo |
| :--- | :--- | :---: | :--- |
| `JWT_MODE` | `jwt.mode` | Sí (`production`) | `jwks` (`hmac` solo local/tests) |
| `JWT_JWKS_URL` | `jwt.jwksUrl` | Sí | `https://auth.miscompras.example.com/auth/v1/oidc/certs` |
| `JWT_ISSUER` | `jwt.issuer` | Sí | `https://auth.miscompras.example.com/auth/v1` |
| `JWT_AUDIENCE` | `jwt.audience` | Sí | `miscompras-api` |
| `JWT_REALM` | `jwt.realm` | No | `miscompras-api` |
| `JWT_LEEWAY_SECONDS` | `jwt.leewaySeconds` | No | `0` (rango permitido `0..5`) |
| `JWT_JWKS_CACHE_SIZE` | `jwt.jwksCacheSize` | No | `10` |
| `JWT_JWKS_CACHE_TTL_SECONDS` | `jwt.jwksCacheTtlSeconds` | No | `3600` |
| `JWT_JWKS_RATE_LIMIT_BUCKET_SIZE` | `jwt.jwksRateLimitBucketSize` | No | `10` (peticiones/minuto) |
| `JWT_JWKS_CONNECT_TIMEOUT_MS` | `jwt.jwksConnectTimeoutMs` | No | `2000` |
| `JWT_JWKS_READ_TIMEOUT_MS` | `jwt.jwksReadTimeoutMs` | No | `3000` |
| `SSE_HEARTBEAT_INTERVAL_SECONDS` | `sse.heartbeatIntervalSeconds` | No | `25` |
| `SSE_REPLAY_PAGE_LIMIT` | `sse.replayPageLimit` | No | `200` |

> **Nota sobre Traefik y streams SSE (`/v1/rooms/*/stream`):**
> `miscompras-backend-srv` responde con `Cache-Control: no-cache`, `X-Accel-Buffering: no` y emite heartbeats periódicos cada `SSE_HEARTBEAT_INTERVAL_SECONDS` (25 s por defecto). En tu configuración dinámica de Traefik (`dynamic/miscompras-middlewares.yml`), **no apliques timeouts HTTP cortos** (como `respondingTimeouts.readTimeout` o `writeTimeout` menores a 60 s) a la ruta `/v1/rooms/*/stream` para evitar cortes prematuros de conexiones SSE activas.

---

## 5. Verificación End-to-End (E2E)

1. **Verificar descubrimiento OIDC y JWKS `RS256`:**
   ```bash
   curl -fsSL https://auth.miscompras.example.com/auth/v1/.well-known/openid-configuration | jq '{issuer, jwks_uri}'
   ```
2. **Probar endpoint protegido con un Access Token emitido por Rauthy:**
   ```bash
   curl -i -H "Authorization: Bearer $RAUTHY_ACCESS_TOKEN" \
     https://api.miscompras.example.com/api/v1/system/ping
   ```
   Debe responder `200 OK` con `subject` igual al claim `sub` del usuario en Rauthy.
3. **Verificar rechazo de Refresh/ID tokens y firmas inválidas:**
   Enviar un Refresh Token o un token manipulado debe devolver `401 Unauthorized` con `ApiErrorResponse` sin detalles internos de criptografía.
4. **Probar el stream SSE de sala:**
   ```bash
   curl -N -H "Authorization: Bearer $RAUTHY_ACCESS_TOKEN" \
     -H "Last-Event-ID: 0" \
     https://api.miscompras.example.com/v1/rooms/<roomId>/stream
   ```
   - Si el usuario es miembro activo: recibe `200 OK` (`text/event-stream`), replay ordenado (`event: timeline_event`) y heartbeats (`event: heartbeat`) cada 25 s.
   - Si el usuario no pertenece a la sala: recibe `403 Forbidden` en JSON (`ApiErrorResponse`) antes de abrir el stream.
