# Guía Paso a Paso: JWT Modo Asimétrico (`JWKS` / `JWT_MODE=jwks` con Rauthy)

Modo asimétrico (`RS256`) donde **Rauthy OIDC** emite los tokens y el BFF **solo los verifica** descargando las claves públicas desde `JWT_JWKS_URL`. Úsalo en **`staging`** y **obligatoriamente en `production`**.

---

## 1. Dónde obtener los valores en el Admin UI de Rauthy

1. Abre el **Admin UI de Rauthy** → menú izquierdo **Clients** → selecciona (o crea) tu cliente del BFF/app (ej. `miscompras-api`).
2. Copia el **Client ID** (ese valor será tu `JWT_AUDIENCE`, ej. `miscompras-api`).
3. En tu navegador, abre `<TU_DOMINIO_RAUTHY>/auth/v1/.well-known/openid-configuration`:
   - Copia el campo **`issuer`** → ese es tu `JWT_ISSUER` (ej. `https://auth.miscompras.example/auth/v1`).
   - Copia el campo **`jwks_uri`** → ese es tu `JWT_JWKS_URL` (ej. `https://auth.miscompras.example/auth/v1/oidc/certs`).

---

## 2. Bloque `.env` mínimo listo para copiar

```dotenv
APP_ENV=production
DB_ENGINE=postgres
DATABASE_URL=jdbc:postgresql://host:5432/miscompras
DATABASE_USER=miscompras
DATABASE_PASSWORD=tu-password
REDIS_ENABLED=true
REDIS_URI=redis://valkey:6379

# Obligatorias en JWKS (https:// obligatorio en staging y production)
JWT_MODE=jwks
JWT_JWKS_URL=https://auth.miscompras.example/auth/v1/oidc/certs
JWT_ISSUER=https://auth.miscompras.example/auth/v1
JWT_AUDIENCE=miscompras-api

# Opcionales (valores por defecto si se omiten)
# JWT_LEEWAY_SECONDS=0
# JWT_JWKS_CACHE_SIZE=10
# JWT_JWKS_CACHE_TTL_SECONDS=3600
# JWT_JWKS_RATE_LIMIT_BUCKET_SIZE=10
# JWT_JWKS_CONNECT_TIMEOUT_MS=2000
# JWT_JWKS_READ_TIMEOUT_MS=3000

CORS_ALLOWED_ORIGINS=https://app.miscompras.example
```

---

## 3. Obtener un `access_token` desde Rauthy

1. Inicia sesión en Rauthy mediante Authorization Code + PKCE (`GET /auth/v1/oidc/authorize?...`).
2. Intercambia el `code` en `POST /auth/v1/oidc/token` (`grant_type=authorization_code`, `code`, `redirect_uri`, `client_id`, `code_verifier`).
3. De la respuesta JSON, copia el campo **`access_token`** (no uses `id_token` ni `refresh_token`).

---

## 4. Probar un endpoint protegido con `curl`

```bash
curl -i https://api.miscompras.example/v1/rooms \
  -H "Authorization: Bearer <PEGA_AQUI_EL_ACCESS_TOKEN>"
```

---

## 5. Errores típicos en `JWKS`

| Error | Causa | Solución |
| :--- | :--- | :--- |
| `ConfigValidationException`: `JWT_JWKS_URL must use https://` | URL con `http://` en `staging` o `production` | Usa `https://` en `JWT_JWKS_URL` (solo `local`/`dev` permiten `http://`). |
| `401 UNAUTHORIZED` (`StandardErrorResponse`) | Enviaste `id_token` / `refresh_token`, o `iss`/`aud` no coinciden | Envía el `access_token`; confirma que `JWT_ISSUER` y `JWT_AUDIENCE` coinciden exactamente con Rauthy. |
| `401` intermitente (token recién emitido) | Reloj desfasado (*clock skew*) entre Rauthy y el contenedor BFF | Sincroniza NTP o sube `JWT_LEEWAY_SECONDS=30` (máximo `300`). |
| Timeout / error TLS hacia `JWT_JWKS_URL` | Red Docker/Caddy no alcanza Rauthy o certificado autofirmado | Verifica conectividad desde el contenedor del BFF y ajusta `JWT_JWKS_CONNECT_TIMEOUT_MS` / `JWT_JWKS_READ_TIMEOUT_MS`. |
