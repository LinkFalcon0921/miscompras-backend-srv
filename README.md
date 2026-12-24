# miscompras-backend-srv

Backend oficial de **MisCompras** construido en **Kotlin 2.5.0**, **Java 21** y **Ktor Server 3.x (CIO)** bajo principios SOLID/DIP y frontera Zero-Knowledge E2EE.

## Documentación clave

- [GEMINI.md](GEMINI.md): estatuto normativo obligatorio (SOLID/DIP, Zero-Knowledge E2EE, versionado `MAJOR.MINOR.HOTFIX`, secretos).
- [ARCHITECTURE.md](ARCHITECTURE.md): capas del servicio, integración con `miscompras-shared-core`, Exposed + Flyway + HikariCP, Lettuce Redis y `StatusPages`.
- [DEPLOYMENT.md](DEPLOYMENT.md): ejecución local con `docker-compose.yml` y guía paso a paso para Dokploy.
- [TESTING.md](TESTING.md): estrategia de pruebas (Kotest, MockK, `testApplication`, Koin `verify()`, Testcontainers) y comandos Gradle.
- [CHANGELOG.md](CHANGELOG.md): historial de versiones.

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

Para desarrollar usando un checkout local de `../miscompras-shared-core`:

```bash
./gradlew check -PuseLocalCore=true
```
