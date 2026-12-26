# DEPLOYMENT.md — Guía de Despliegue Local y en Dokploy

## 1. Despliegue Local con Docker Compose

### Prerrequisitos
- Docker Desktop / Docker Engine con `docker compose` v2.
- Credenciales de GitHub Packages (`GPR_USER` y `GPR_KEY` con permiso `read:packages`) para resolver `miscompras-shared-core` en la etapa `builder`.

### Pasos
1. Copia el archivo de ejemplo y completa tus valores:
   ```bash
   cp .env.example .env
   ```
2. Levanta PostgreSQL 17, Valkey 9.2.2 y el servicio Ktor (`compose.yml`):
   ```bash
   DOCKER_BUILDKIT=1 docker compose up --build
   ```
3. Verifica los endpoints de salud:
   ```bash
   curl -i http://localhost:8080/health/live
   curl -i http://localhost:8080/health/ready
   ```
4. Para detener y limpiar volúmenes locales:
   ```bash
   docker compose down -v
   ```

> **Desarrollo local del backend fuera de Docker:** puedes levantar solo las dependencias con `docker compose up -d postgres valkey` y ejecutar el backend desde IntelliJ o `./gradlew run` (usando `-PuseLocalCore=true` si tienes `../miscompras-shared-core` clonado localmente).

---

## 2. Despliegue en Dokploy (Paso a Paso)

### 2.1 Creación de la aplicación
1. En **Dokploy**, crea un nuevo proyecto (por ejemplo `miscompras`) y añade dos servicios tipo **Application**:
   - `miscompras-backend-staging` (conectado a la rama `staging`).
   - `miscompras-backend-prod` (conectado a la rama `main`).
2. En **Source**, selecciona **GitHub**, elige el repositorio `miscompras-backend-srv` y la rama correspondiente.
3. En **Build Type**, selecciona **Dockerfile** y apunta a `./Dockerfile` (contexto `.`).

### 2.2 Build Args (SOLO etapa `builder`)
En Dokploy -> **Environment** -> **Build Arguments** (o sección `Build Args`), configura:
```env
GPR_OWNER=<owner-github>
GPR_USER=<usuario-o-bot-github>
GPR_KEY=<pat-con-read-packages>
# Opcional: fuerza una versión específica de com.miscompras.core sobre libs.versions.toml
CORE_VERSION=
```
> **Seguridad:** El `Dockerfile` multi-etapa declara `ARG GPR_OWNER`, `ARG GPR_USER`, `ARG GPR_KEY` y `ARG CORE_VERSION=""` **exclusivamente** en la etapa `builder`, pasándolos únicamente de forma inline al comando `RUN ./gradlew --no-daemon installDist` (nunca en `ENV`). La imagen final `runtime` solo copia la distribución compilada (`/app`) y corre con usuario no-root (`appuser`), sin rastros de credenciales de GitHub Packages.

> **Override de versión de `miscompras-shared-core`:**
> - En local: `-Pcore.version=X.Y.Z` o `CORE_VERSION=X.Y.Z`.
> - En desarrollo contra un checkout local sin publicar: `-PuseLocalCore=true` (y opcionalmente `-PlocalCorePath=../miscompras-shared-core`).
> - En Docker/Dokploy: pasa `--build-arg CORE_VERSION=X.Y.Z` (si queda vacío, se usa la versión `miscompras-core` declarada en `gradle/libs.versions.toml`).

### 2.3 Environment Variables por ambiente

Configura estas variables en Dokploy -> **Environment Variables** (separadas para `staging` y `production`):

| Variable | `staging` | `production` | Notas |
| :--- | :--- | :--- | :--- |
| `APP_ENV` | `staging` | `production` | Activa logging JSON estructurado (`logstash-logback-encoder`). |
| `PORT` | `8080` | `8080` | Puerto interno escuchado por Ktor CIO. |
| `LOG_LEVEL` | `INFO` | `INFO` | Nivel raíz de Logback (`DEBUG`/`INFO`/`WARN`). |
| `DATABASE_URL` | `jdbc:postgresql://<host>:5432/miscompras_staging` | `jdbc:postgresql://<host>:5432/miscompras_prod` | Usar red interna de Dokploy si Postgres corre en el mismo servidor. |
| `DATABASE_USER` | `<user_staging>` | `<user_prod>` | Usuario con permisos de migración Flyway. |
| `DATABASE_PASSWORD` | `<secret_staging>` | `<secret_prod>` | Secreto gestionado en Dokploy. |
| `REDIS_URI` | `redis://:<pass>@<host>:6379/0` | `redis://:<pass>@<host>:6379/0` | URI compatible con Lettuce (prioritaria sobre `REDIS_URL`). |
| `JWT_SECRET` | `<secreto-min-32-chars>` | `<secreto-min-32-chars-unico>` | **Nunca** reutilizar entre ambientes. |
| `JWT_ISSUER` | `https://api-staging.miscompras.app` | `https://api.miscompras.app` | Emisor esperado en tokens JWT. |
| `JWT_AUDIENCE` | `miscompras-clients-staging` | `miscompras-clients` | Audiencia esperada en tokens JWT. |
| `CORS_ALLOWED_ORIGINS` | `https://staging.miscompras.app` | `https://miscompras.app` | Lista separada por comas, sin `*` en producción. |
| `RATE_LIMIT_DEFAULT_RPM` | `120` | `120` | Límite por minuto del bucket `default`. |

### 2.4 Healthchecks en Dokploy / Traefik
Configura las sondas del contenedor y del balanceador:
- **Container Healthcheck (Liveness):** ya incluido en el `Dockerfile` apuntando a `GET /health/live` (cada 30s, timeout 5s, start-period 20s, 3 reintentos).
- **Zero-Downtime / Readiness en Dokploy:** configura la ruta de healthcheck del proxy/deploy a:
  - Path: `/health/ready`
  - Port: `8080`
  - Expected HTTP Status: `200`
  - Nota: `/health/ready` devuelve `503` si PostgreSQL o Redis no responden, evitando dirigir tráfico a réplicas degradadas.

### 2.5 Webhooks para `staging` y `main`
> **Nota de fase:** Actualmente los workflows en `.github/workflows/` cubren únicamente gobernanza de ramas, versionado y tagging en `main`. La automatización de build/CD y los webhooks de Dokploy se habilitarán en la fase de despliegue.

1. En cada servicio de Dokploy (`staging` y `prod`), activa **Auto Deploy** y copia su **Webhook URL**.
2. En GitHub -> **Settings** -> **Webhooks** -> **Add webhook**:
   - Payload URL: URL del webhook de Dokploy.
   - Content type: `application/json`.
   - Events: `Just the push event`.
3. Flujo automático (cuando se active la fase de despliegue):
   - Merge a `staging` (vía `promote-to-staging.yml`) -> dispara deploy automático en `miscompras-backend-staging`.
   - Merge a `main` (vía `promote-to-main.yml`) -> dispara `release-tag.yml` (crea tag anotado `vX.Y.Z` y GitHub Release) y deploy automático en `miscompras-backend-prod`.

### 2.6 Rollback por Tag
Si una versión en producción presenta incidencias:
1. Identifica el último tag estable en GitHub Releases (ejemplo: `v0.1.0`).
2. **Opción A (Dokploy directo):** En `miscompras-backend-prod` -> **Deployments**, haz clic en **Rollback** sobre el deployment anterior exitoso, o cambia temporalmente la referencia de Git al tag `v0.1.0` y ejecuta **Redeploy**.
3. **Opción B (Git revert controlado):** Crea un `hotfix/*` o `git revert` sobre `main` siguiendo el flujo de emergencia (y sincroniza `main -> staging -> develop`) verificando que las migraciones de Flyway sean compatibles hacia atrás (Flyway no hace rollback automático de DDL destructivo; aplicar siempre migraciones *expand-and-contract*).
4. Valida `/health/live`, `/health/ready` y logs JSON tras el rollback.

---

## 3. Checklist de Regresión en Vivo (Rauthy + Supabase Pooler)

Ejecuta esta verificación manual al promover cambios de Auth/JWKS o persistencia hacia `staging` / `production`:

| Área | Verificación | Criterio **Pass** | Criterio **Fail** |
| :--- | :--- | :--- | :--- |
| **Supabase Session Pooler (`:5432`)** | Arrancar con `FLYWAY_DATABASE_URL` apuntando a `:5432?sslmode=require` y `DATABASE_URL` a `:6543?prepareThreshold=0&sslmode=require`. | Logs muestran migraciones Flyway completadas usando la URL dedicada, sin errores de `pg_advisory_lock`, y el pool temporal de Flyway se cierra tras migrar. | Timeout/error de lock en Flyway o conexiones residuales en `:5432`. |
| **Supabase Transaction Pooler (`:6543`)** | Ejecutar `GET /health/ready`, creación concurrente de tarjetas/salas y `PATCH` con `expectedVersion`. | `200 OK` en `/health/ready`, `201`/`200` en mutaciones, `409` limpio en colisión optimista, sin errores `prepared statement "..." already exists` ni `WARN` de `prepareThreshold=0`. | Error `SQLState 42P05` / `26000` o advertencia al arrancar por `:6543` sin `prepareThreshold=0`. |
| **Rauthy OIDC (`JWT_MODE=jwks`)** | Validar configuración fail-fast y enviar requests con token válido (`kid` activo), token expirado, `iss`/`aud` inválido y `kid` desconocido. | Token válido responde `200`/`201`; todos los inválidos responden `401` JSON uniforme sin filtrar stack traces ni claims. En `staging`/`production` rechaza `http://` en `JWT_JWKS_URL`. | `500`, aceptación de token inválido o arranque permitido sin HTTPS. |
| **Rotación de llaves Rauthy** | Rotar/añadir nueva llave `kid` en Rauthy y enviar un request autenticado con el nuevo JWT sin reiniciar el BFF. | El BFF refresca JWKS automáticamente (respetando caché/rate-limit) y acepta el token nuevo sin caída de servicio. | `401` persistente hasta reiniciar el contenedor. |

---

## 4. Publicación en GHCR (`linux/amd64`), Dokploy y Proxy Caddy

### 4.1 Imagen y Tags en GHCR
El workflow [`.github/workflows/ghcr-publish.yml`](.github/workflows/ghcr-publish.yml) construye la imagen para **`linux/amd64`** (compatible con Debian 13 local y servidores Ubuntu en Hetzner), la escanea con **Trivy** (`vuln,secret`, severidad `CRITICAL`, `ignore-unfixed: true`, `exit-code: 1`) y solo publica si el escaneo pasa en verde:

- **Imagen:** `ghcr.io/<owner>/miscompras-backend-srv` (en minúsculas).
- **Disparadores:** únicamente `push` en `main`, ramas `docker/*` y `workflow_dispatch` manual (nunca en `pull_request` ni `pull_request_target`).
- **Tags publicados:**
  - En `main`: `:PROD`, `:<service-version>` (leído de `gradle.properties`) y `:sha-<short>`.
  - En `docker/*`: `:<branch-slug>` (reemplazando `/` por `-`) y `:sha-<short>` (sin tocar `:PROD` ni el tag semver).

### 4.2 Visibilidad Pública vs. Privada y Despliegue en Dokploy
- **Repositorios y paquete GHCR públicos (configuración actual):**
  - La imagen pública en GHCR **no** está sujeta al límite gratuito de 500 MB y Dokploy (tanto en Debian 13 local como en Hetzner Ubuntu) puede hacer `docker pull ghcr.io/<owner>/miscompras-backend-srv:PROD` de forma **anónima sin configurar PAT**.
  - Aunque `miscompras-shared-core` sea público, GitHub Packages Maven exige autenticación en build-time; el `Dockerfile` monta `gpr_user` y `gpr_key` exclusivamente mediante **BuildKit Secrets** (`/run/secrets/*`), usando `secrets.GITHUB_TOKEN` en Actions y `compose.yml` `build.secrets` en local.
- **Si el paquete GHCR o `com.miscompras.core` se configuraran como privados:**
  - En GitHub Packages (`com.miscompras.core`) -> **Package settings** -> **Manage Actions access**, concede permiso **Read** a `miscompras-backend-srv`.
  - En Dokploy (Debian 13 local / Hetzner Ubuntu), configura un **Classic PAT** con scope único `read:packages` para hacer pull desde `ghcr.io`.
  - Mantén limpieza periódica de tags temporales `docker/*` en GHCR para conservar espacio (especialmente si el paquete es privado bajo la cuota gratuita de 500 MB).

### 4.3 Proxy inverso Caddy (SSE + TLS)
Si expones el BFF detrás de **Caddy**, desactiva el buffering de respuesta en `reverse_proxy` para que el stream SSE (`GET /v1/rooms/{roomId}/stream`) entregue eventos y heartbeats en tiempo real sin retener frames:

```caddyfile
api.miscompras.example.com {
    reverse_proxy miscompras-bff-app:8080 {
        flush_interval -1
    }
}
```

- **TLS y `JWT_JWKS_URL`:** en `staging` y `production`, `DefaultEnvConfigLoader` exige `https://` en `JWT_JWKS_URL`. Asegúrate de que el certificado de Rauthy (Caddy/Let's Encrypt) sea confiable para la JVM (`cacerts`) antes de activar `JWT_MODE=jwks`.

### 4.4 Verificación local de cero secretos en capas
Antes o después de construir localmente con BuildKit (`DOCKER_BUILDKIT=1 docker compose build app`), inspecciona el historial completo de capas para confirmar que no aparece `GPR_KEY`, `GPR_USER` ni credenciales en ningún `RUN` o `ENV`:

```bash
docker history --no-trunc ghcr.io/<owner>/miscompras-backend-srv:PROD
```
