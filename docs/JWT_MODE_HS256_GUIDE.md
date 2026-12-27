# Guía Paso a Paso: JWT Modo Simétrico (`HS256` / `JWT_MODE=hmac`)

Modo simétrico donde el propio BFF **emite y verifica** tokens JWT usando un secreto compartido (`JWT_SECRET`). Úsalo únicamente en **local**, **`dev`** y **tests** (en `production`, el BFF exige `JWT_MODE=jwks`).

---

## 1. Generar el secreto de 32+ bytes

El secreto (`JWT_SECRET`) debe tener **al menos 32 bytes** en UTF-8.

- **Windows (PowerShell):**
  ```powershell
  [Convert]::ToBase64String((1..32 | ForEach-Object { Get-Random -Maximum 256 }))
  ```
- **Linux / macOS:**
  ```bash
  openssl rand -base64 32
  ```

---

## 2. Bloque `.env` mínimo listo para copiar

```dotenv
APP_ENV=local
DB_ENGINE=turso
DATABASE_URL=jdbc:sqlite:./dev.db
REDIS_ENABLED=false

# Obligatorias en HS256
JWT_MODE=hmac
JWT_SECRET=pega-aqui-tu-secreto-de-al-menos-32-bytes
JWT_ISSUER=http://localhost:8080
JWT_AUDIENCE=miscompras-clients

# Opcionales (valores por defecto si se omiten)
# JWT_REALM=miscompras-api
# JWT_EXPIRATION_SECONDS=3600
# JWT_LEEWAY_SECONDS=0

CORS_ALLOWED_ORIGINS=http://localhost:3000
```

---

## 3. Generar un JWT de prueba válido

El BFF (`extractHmacPrincipalPayload`) exige exactamente estos claims en el payload:
- `sub`: ID de usuario no vacío (ej. `"user-1"`).
- `jti`: ID único del token no vacío (ej. `"jti-1"`).
- `iss`: igual a `JWT_ISSUER`.
- `aud`: igual a `JWT_AUDIENCE`.
- `typ`: `"access"` (obligatorio).
- `iat`, `nbf`, `exp`: timestamps Unix en segundos (`exp` en el futuro).

Comando rápido con Python (`pip install pyjwt`):

```bash
python -c "import jwt, time; now=int(time.time()); print(jwt.encode({'sub':'user-1','jti':'jti-1','iss':'http://localhost:8080','aud':'miscompras-clients','typ':'access','iat':now,'nbf':now,'exp':now+3600}, 'pega-aqui-tu-secreto-de-al-menos-32-bytes', algorithm='HS256'))"
```

---

## 4. Probar un endpoint protegido con `curl`

```bash
curl -i http://localhost:8080/v1/rooms \
  -H "Authorization: Bearer <PEGA_AQUI_EL_JWT>"
```

---

## 5. Errores comunes en `HS256`

| Error | Causa | Solución |
| :--- | :--- | :--- |
| `ConfigValidationException`: `Invalid JWT_SECRET length` | `JWT_SECRET` tiene menos de 32 bytes | Genera un secreto nuevo de 32+ bytes con el comando del paso 1. |
| `IllegalArgumentException`: `JWT_MODE must be 'jwks' in production` | Usaste `APP_ENV=production` con `JWT_MODE=hmac` | Cambia a `APP_ENV=local` / `dev` o usa la [guía JWKS](JWT_MODE_JWKS_GUIDE.md). |
| `401 UNAUTHORIZED` (`StandardErrorResponse`) | Falta `typ: "access"`, `jti`, `sub`, o `iss`/`aud` no coinciden | Verifica que el token tenga `typ="access"`, `jti` no vacío y `iss`/`aud` idénticos al `.env`. |
