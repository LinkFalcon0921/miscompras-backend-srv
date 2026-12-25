# ADR-003: Delegación de Identidad a Rauthy (OIDC/JWKS) y Seguridad en Borde Traefik

- **Estado:** Aprobado para Fase 3 (`0.4.1`+)
- **Fecha:** 2026-12-25
- **Contexto del proyecto:** `miscompras-backend-srv` (Kotlin `2.5.0`, Java `21`, Ktor `3.6.3` CIO, Dokploy + Traefik)

---

## 1. Contexto y Motivación

Un BFF *Zero-Knowledge E2EE* no debe reinventar ni almacenar credenciales primarias de usuario (hashes de contraseñas, flujos de recuperación por correo, credenciales WebAuthn/FIDO2 ni secretos OAuth de terceros) dentro de su base de datos de negocio.

Para habilitar autenticación moderna en clientes móviles KMP y web:
- Necesitamos **Passkeys (FIDO2/WebAuthn)** nativas (huellas digitales y biometría del dispositivo).
- Necesitamos preparar federación futura con **Google** y **Microsoft/Outlook** vía OIDC *upstream*.
- El despliegue objetivo corre en **Dokploy** con presupuesto de recursos acotado, donde **Traefik** actúa como proxy inverso y terminador TLS delante del BFF.

---

## 2. Decisión de Proveedor de Identidad (IdP): Rauthy

Adoptar **Rauthy** como Identity Provider (IdP) OIDC centralizado y desacoplado de `miscompras-backend-srv`:

- **Justificación técnica y operativa:**
  - Escrito en **Rust**, licencia **Apache 2.0**, consumo de memoria extremadamente bajo (**~35–57 MB RAM** en operación normal).
  - Soporte nativo de **OIDC / OAuth 2.1**, **Passkeys (FIDO2/WebAuthn)** para autenticación biométrica sin contraseña, y **Upstream OIDC Providers** (Google, Microsoft/Outlook) sin modificar el código del backend.
  - Emite tokens **JWT firmados asimétricamente (`RS256`)** y expone el endpoint estándar **`/.well-known/jwks.json`**.
- **Frontera de responsabilidad:**
  - Rauthy gestiona cuentas, sesiones OIDC, Passkeys, MFA y rotación de llaves.
  - `miscompras-backend-srv` actúa exclusivamente como **Resource Server / BFF stateless**: valida el Bearer JWT entrante, extrae `AuthenticatedPrincipalPayload` (`sub` -> `userId`, `jti` -> `tokenId`) y aplica autorización por sala/rol y Zero-Knowledge E2EE.

---

## 3. Integración Stateless con Ktor (`JwtVerifierProvider` Dual)

El puerto `TokenService` (`contracts/.../security/SecurityContracts.kt`) y el puente Ktor (`JwtVerifierProvider` en el módulo principal) soportarán un **modo dual configurable** vía `EnvConfigLoader`:

1. **Modo `HMAC256` local (`local` / tests unitarios y de integración offline):**
   - Usa `JWT_SECRET` simétrico (>= 32 bytes, validado *fail-fast* por `JwtConfig`).
   - Permite tests deterministas con `TokenService.generateToken(userId)` sin levantar Rauthy ni depender de red.
2. **Modo `JWKS` remoto (`staging` / `production`):**
   - Valida tokens **`RS256`** emitidos por el cliente OIDC configurado en Rauthy, verificando `issuer`, `audience` y firma contra el endpoint JWKS de Rauthy.
   - **Caché de llaves públicas y rotación sin reinicio:** el proveedor JWKS cachea las llaves en memoria (con TTL y *rate-limited refresh* por `kid` desconocido), permitiendo rotar llaves en Rauthy sin reiniciar ni redeployar el BFF.
   - En modo `JWKS`, el backend **no** emite tokens de acceso (`generateToken` no se expone como endpoint de login; la emisión recae en Rauthy).

---

## 4. Rate Limit en 2 Capas y Seguridad Traefik en Dokploy

Para proteger el BFF contra abuso volumétrico y ataques de fuerza bruta manteniendo reglas estrictas de operación en Dokploy:

### Capa 1 — Borde en Traefik (IP + TLS)
- **Terminación TLS:** Traefik absorbe HTTPS/TLS en el borde y reenvía tráfico HTTP interno al contenedor Ktor CIO (respetando `CorsConfig.trustForwardedHeaders` / `X-Forwarded-*`).
- **Rate limit duro por IP:** configurado mediante archivo dinámico aislado **`dynamic/miscompras-middlewares.yml`** (ej. `rateLimit` por IP origen para absorber picos y tráfico malicioso antes de tocar la JVM).
- **Reglas operativas obligatorias en Dokploy:**
  1. **NUNCA editar `dynamic/dokploy.yml`** para configurar middlewares o rutas de `miscompras-backend-srv`; cualquier personalización vive únicamente en `dynamic/miscompras-middlewares.yml`.
  2. **Mantener el dashboard de Traefik cerrado** (deshabilitado o sin exposición pública) en todos los entornos.

### Capa 2 — Aplicación en Ktor + Valkey (`userId` + Rutas Sensibles)
- Una vez superado el borde Traefik y validado el JWT, Ktor aplica límites finos respaldados por **Valkey** ([ADR-002](ADR-002-valkey-stateless-state.md)) usando `RateLimitConfig`:
  - **`API` general (`defaultRequestsPerMinute`):** cuota por `userId` autenticado (evita que usuarios detrás de una misma IP NAT se bloqueen entre sí tras autenticarse, mientras protege contra abuso por cuenta).
  - **`MUTATIONS` (`mutationsRequestsPerMinute`):** cuota específica para endpoints mutantes (`POST`/`PUT`/`PATCH`/`DELETE`).
  - **`AUTH_STRICT` (`authRequestsPerMinute`):** cuota estricta para rutas sensibles como canje de invitaciones (`/v1/rooms/{roomId}/invites/redeem`), revocación de sesiones y bootstrap.

---

## 5. Consecuencias

### Positivas
- Cero almacenamiento de contraseñas, credenciales WebAuthn ni secretos OAuth en la base de datos de MisCompras.
- Incorporación de Passkeys (huella/biometría) y futuros logins con Google/Microsoft sin reescribir endpoints de negocio.
- Rotación transparente de llaves `RS256` vía JWKS sin downtime.
- Defensa en profundidad: Traefik frena inundaciones por IP en el borde y Ktor+Valkey protege cuotas por `userId` y rutas críticas.

### Trade-offs / Costos asumidos
- Nuevo componente de infraestructura (Rauthy) a operar en Dokploy en `staging`/`production` (mitigado por su huella de ~35–57 MB RAM y despliegue en contenedor único).
- Necesidad de mantener compatibilidad dual (`HMAC256` en tests rápidos y `JWKS` en entornos reales), mitigada mediante pruebas de contrato sobre `JwtVerifierProvider` con un servidor JWKS simulado en `testApplication` / MockWebServer.
