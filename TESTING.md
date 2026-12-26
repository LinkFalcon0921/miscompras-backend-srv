# TESTING.md — Estrategia y Pirámide de Pruebas

Este documento define la estrategia de pruebas de `miscompras-backend-srv`. Las dependencias, source sets y umbrales de cobertura quedan configurados desde Fase 0; las suites concretas se activan conforme avanzan las fases funcionales.

---

## 1. Pirámide de Pruebas

```mermaid
flowchart TB
    IT["3. Pruebas de Integración (Testcontainers 2.0.5)<br/>PostgreSQL 17 (Flyway + Exposed) y Valkey 9.2.2 (Lettuce)<br/>src/integrationTest/kotlin"]
    HTTP["2. Pruebas de Endpoints Locales (Ktor testApplication)<br/>HTTP/JSON, Auth JWT, RateLimit, CORS, StatusPages, SSE<br/>src/test/kotlin"]
    UNIT["1. Pruebas Unitarias y Grafo DI (Kotest + MockK + Koin verify)<br/>EnvConfigLoader, DefaultJwtTokenService, lógica de dominio<br/>src/test/kotlin"]

    IT --> HTTP --> UNIT
```

### Nivel 1 — Unitarias y Grafo Koin (`src/test/kotlin`)
- **Framework:** Kotest (`kotest-runner-junit5`, `kotest-assertions-core`, `kotest-assertions-json`, `kotest-property`) + **MockK**.
- **Alcance:**
  - Validación fail-fast de `DefaultEnvConfigLoader` (variables presentes, ausentes, inválidas).
  - `DefaultJwtTokenService` (emisión, verificación de firma, expiración, issuer/audience).
  - Verificación estática del grafo de dependencias con `koin-test` (`appModule.verify()`).
  - Sin dependencias externas ni contenedores Docker.

### Nivel 2 — Endpoints Locales (`src/test/kotlin`)
- **Framework:** `ktor-server-test-host` (`testApplication`), `ktor-client-content-negotiation`, `ktor-client-sse` + **MockK** para puertos (`DatabaseFactory`, `CacheStore`, `RoomEventBroadcaster`).
- **Alcance:**
  - `GET /health/live` -> `200 OK`.
  - `GET /health/ready` -> `200 OK` cuando PostgreSQL y Redis reportan salud, `503 Service Unavailable` cuando alguno cae.
  - `GET /api/v1/system/ping` -> `401` con `ApiErrorResponse` sin JWT, `200` con JWT válido, `429` al exceder el bucket de rate limit.
  - Headers CORS (`Access-Control-Allow-Origin`, `Idempotency-Key`, `Authorization`, `X-Request-Id`, `X-Client-Attestation`).
  - `GET /api/v1/system/sse-ping` consumido con `ktor-client-sse` validando la recepción de `RoomEvent.Heartbeat` en `RoomEventEnvelope`.

### Nivel 3 — Integración con Docker (`src/integrationTest/kotlin`)
- **Framework:** **Testcontainers `2.0.5`** (`org.testcontainers:testcontainers`, `org.testcontainers:testcontainers-postgresql`, `GenericContainer("valkey/valkey:9.2.2-alpine")`).
- **Alcance:**
  - Valkey 9.2.2 real (`ValkeyAdaptersIntegrationSpec`): scripts Lua CAS/CAD de `DefaultValkeyIdempotencyStore`, ventana atómica `INCR` + `PEXPIRE` en `DefaultValkeyRateLimitStore`, `DefaultValkeyCacheStore` y Pub/Sub fan-out en `DefaultValkeyRoomEventBroadcaster`.
  - PostgreSQL 17 + Valkey 9.2.2 E2E (`PostgresAndE2eRestSseIntegrationSpec`): `/health/ready`, flujo completo REST → Valkey Pub/Sub → SSE, replay por `GET /v1/rooms/{roomId}/timeline` y concurrencia real sobre `rooms.current_sequence`.

---

## 2. Comandos Gradle

| Comando | Descripción | Requiere Docker |
| :--- | :--- | :---: |
| `./gradlew ktlintCheck` | Verifica formato y estilo Kotlin (ktlint). | No |
| `./gradlew ktlintFormat` | Corrige automáticamente formato Kotlin. | No |
| `./gradlew test` | Ejecuta pruebas unitarias y de endpoints locales (`src/test/kotlin`). | No |
| `./gradlew integrationTest` | Ejecuta pruebas de integración con Testcontainers (`src/integrationTest/kotlin`). | Sí |
| `./gradlew koverVerify` | Verifica que la cobertura de líneas sea **>= 80%**. | No |
| `./gradlew check` | Ejecuta `ktlintCheck`, `test` y validaciones offline (desacoplado de `integrationTest`). | No |

### Pruebas manuales y automatizadas en Docker Desktop (`0.6.0`)
1. Copia `.env.example` a `.env` y completa `GPR_USER` / `GPR_KEY` (`read:packages`):
   ```bash
   cp .env.example .env
   ```
2. Ejecuta las pruebas de integración reales contra **PostgreSQL 17 + Valkey 9.2.2** con Docker Desktop abierto:
   ```bash
   ./gradlew integrationTest
   ```
3. Para levantar el stack completo en Docker Desktop y ejecutar pruebas manuales:
   - Guía paso a paso (Modo A/B, `.env`, `curl` y troubleshooting): [docs/how-to/LOCAL_DOCKER_DESKTOP_TESTING.md](docs/how-to/LOCAL_DOCKER_DESKTOP_TESTING.md).
   - Checklist formal Pass/Fail con Postman, Valkey TTL y evidencia de PR: [docs/testing/SMOKE_TEST_GUIDE.md](docs/testing/SMOKE_TEST_GUIDE.md).

### Desarrollo con `miscompras-shared-core` local
Si tienes el repositorio `../miscompras-shared-core` en tu máquina, puedes añadir `-PuseLocalCore=true` a cualquier comando:
```bash
./gradlew ktlintCheck check koverVerify -PuseLocalCore=true
```
