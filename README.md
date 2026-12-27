# miscompras-backend-srv

Backend oficial de **MisCompras** construido en **Kotlin 2.5.0**, **Java 21** y **Ktor Server 3.x (CIO)** bajo principios SOLID/DIP y frontera Zero-Knowledge E2EE.

## Documentación clave

- [GEMINI.md](GEMINI.md): estatuto normativo obligatorio (SOLID/DIP, Zero-Knowledge E2EE, versionado `MAJOR.MINOR.HOTFIX`, secretos).
- [ARCHITECTURE.md](ARCHITECTURE.md): capas del servicio, integración con `miscompras-shared-core`, Exposed + Flyway + HikariCP, Lettuce Redis y `StatusPages`.
- [DEPLOYMENT.md](DEPLOYMENT.md): ejecución local con `compose.yml` y guía paso a paso para Dokploy.
- [TESTING.md](TESTING.md): estrategia de pruebas (Kotest, MockK, `testApplication`, Koin `verify()`, Testcontainers) y comandos Gradle.
- [docs/ROADMAP_AND_VERSIONING.md](docs/ROADMAP_AND_VERSIONING.md): mapeo oficial de Fases ↔ Versiones (`0.1.x` a `1.0.0`) y regla de incremento `MAJOR.MINOR.HOTFIX`.
- [docs/ENVIRONMENT_AND_CONFIG_REFERENCE.md](docs/ENVIRONMENT_AND_CONFIG_REFERENCE.md): documentación completa de `0.8.0`, variables de entorno, valores por defecto y validación *fail-fast*.
- [docs/PROCESS_FLOWCHARTS.md](docs/PROCESS_FLOWCHARTS.md): diagramas de flujo Mermaid por categoría (auth anónima, bootstrap, salas/snapshot, invitaciones/miembros, tarjetas/SSE y salud/migración dual).
- [docs/BUILD_AND_PLUGIN_PHASES.md](docs/BUILD_AND_PLUGIN_PHASES.md): evolución por fases (0.1–0.3) del stack, acceso a GitHub Packages, `build-logic` y jerarquía DSL de `miscompras-shared-core`.
- [docs/BRANCHING_AND_RELEASES.md](docs/BRANCHING_AND_RELEASES.md): gobernanza de ramas (`feature/* -> develop -> staging -> main`), versionado `MAJOR.MINOR.HOTFIX`, workflows y etiquetado automático `vX.Y.Z`.
- [docs/JWT_AUTH_MODES.md](docs/JWT_AUTH_MODES.md): guía de configuración y prueba de modos JWT (`hmac` vs `jwks` / Rauthy OIDC).
- [contracts/README.md](contracts/README.md): estatuto normativo, catálogo y reglas estrictas del submódulo puro `:contracts`.
- [docs/PHASE_1_ARCHITECTURE_AND_CONTRACTS.md](docs/PHASE_1_ARCHITECTURE_AND_CONTRACTS.md): diseño de Fase 1 por anillos (Anillo 0, 1 y 2), alineación con `com.miscompras.core` v2.1, matriz de tests Kotest y plan 1.1–1.3.
- [docs/PHASE_3_STATELESS_BFF_PLAN.md](docs/PHASE_3_STATELESS_BFF_PLAN.md): plan técnico de Fase 3 (`0.4.0`–`0.6.0`) y auditoría *Shared-Core First*.
- [docs/adr/ADR-001-dual-database-turso-postgres.md](docs/adr/ADR-001-dual-database-turso-postgres.md): ADR formal de persistencia dual Turso (libSQL vía Exposed JDBC) y PostgreSQL.
- [docs/adr/ADR-002-valkey-stateless-state.md](docs/adr/ADR-002-valkey-stateless-state.md): ADR formal de estado distribuido, idempotencia y Pub/Sub con Valkey.
- [docs/adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md](docs/adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md): ADR formal de delegación de identidad a Rauthy (OIDC/JWKS) y seguridad en borde Traefik.
- [docs/how-to/VALKEY_STATELESS_SETUP.md](docs/how-to/VALKEY_STATELESS_SETUP.md): guía práctica para configurar Valkey o modo `InMemory` en local, Docker y Dokploy.
- [docs/how-to/TRAEFIK_EDGE_RATELIMIT_DOKPLOY.md](docs/how-to/TRAEFIK_EDGE_RATELIMIT_DOKPLOY.md): guía práctica para configurar rate limiting Capa 1 en Traefik/Dokploy (`dynamic/miscompras-middlewares.yml`).
- [docs/how-to/RAUTHY_OIDC_JWKS_DOKPLOY.md](docs/how-to/RAUTHY_OIDC_JWKS_DOKPLOY.md): guía paso a paso para desplegar Rauthy OIDC (`RS256`/JWKS, Passkeys y upstream OIDC) en Dokploy y verificar `0.5.0` E2E.
- [docs/how-to/LOCAL_DOCKER_DESKTOP_TESTING.md](docs/how-to/LOCAL_DOCKER_DESKTOP_TESTING.md): guía lineal paso a paso (con `.env.example`, `docker compose`, JWT local y smoke test `curl` REST + SSE) para levantar y probar `0.6.0` en Docker Desktop.
- [CONTRIBUTING.md](CONTRIBUTING.md): guía de contribución, convención de ramas y Conventional Commits.
- [CHANGELOG.md](CHANGELOG.md): historial de versiones.

## Flujo de Ramas y Releases

El servicio sigue estrictamente la cadena de promoción **`feature/*` (o `fix/*`, `chore/*`, `docs/*`, `refactor/*`) → `develop` → `staging` → `main` (+ tag anotado `vX.Y.Z`)**, con soporte para `hotfix/* → main` y back-merge `main → staging → develop`. Consulta las reglas de validación, workflows activos y Branch Protection en [docs/BRANCHING_AND_RELEASES.md](docs/BRANCHING_AND_RELEASES.md).

## Inicio rápido (Local)

```bash
cp .env.example .env
docker compose up --build
```

Endpoints de infraestructura disponibles:
- `GET /health/live` — liveness probe (`200 OK`)
- `GET /health/ready` — readiness probe verificando PostgreSQL y Redis (`200 OK` / `503`)
- `GET /api/v1/system/ping` — ruta de humo protegida (JWT + Rate Limit)
- `GET /api/v1/system/sse-ping` — ruta SSE de humo (`RoomEvent.Heartbeat`)

## Comandos Gradle principales

```bash
./gradlew ktlintCheck
./gradlew test
./gradlew integrationTest
./gradlew koverVerify
./gradlew check
```

## Consumo de `miscompras-shared-core` (`build-logic`)

El repositorio centraliza la resolución y el versionado de `com.miscompras.core` mediante dos plugins Gradle en `build-logic/`:

- `com.miscompras.core.repositories` (Settings): registra GitHub Packages (`gpr.owner` / `GPR_OWNER` / `GITHUB_REPOSITORY_OWNER` + credenciales `gpr.user`/`gpr.key`, `GPR_USER`/`GPR_KEY` o `GITHUB_ACTOR`/`GITHUB_TOKEN`) y soporta composite build local.
- `com.miscompras.core.consumer` (Project): agrega `shared-models`, `shared-contracts` y `shared-domain` configurables vía DSL `miscomprasCore { ... }` y resuelve la versión con prioridad:
  1. `-Pcore.version=X.Y.Z` o `core.version` en `gradle.properties`
  2. Variable de entorno `CORE_VERSION`
  3. Versión por defecto `miscompras-core` en `gradle/libs.versions.toml`

Override temporal de versión del core:

```bash
./gradlew dependencyInsight --dependency com.miscompras.core:shared-domain --configuration runtimeClasspath -Pcore.version=0.1.0
# o mediante variable de entorno:
CORE_VERSION=0.1.0 ./gradlew build
```

Desarrollo usando un checkout local de `miscompras-shared-core` (sin publicar):

```bash
./gradlew check -PuseLocalCore=true
# ruta personalizada opcional:
./gradlew check -PuseLocalCore=true -PlocalCorePath=../otra-ruta/miscompras-shared-core
```
