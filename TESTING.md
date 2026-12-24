# TESTING.md — Estrategia y Pirámide de Pruebas

Este documento define la estrategia de pruebas de `miscompras-backend-srv`. Las dependencias, source sets y umbrales de cobertura quedan configurados desde Fase 0; las suites concretas se activan conforme avanzan las fases funcionales.

---

## 1. Pirámide de Pruebas

```mermaid
flowchart TB
    IT["3. Pruebas de Integración (Testcontainers)<br/>PostgreSQL 16 (Flyway + Exposed) y Redis 7 (Lettuce)<br/>src/integrationTest/kotlin"]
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
- **Framework:** **Testcontainers** (`postgresql`, `junit-jupiter`, `GenericContainer("redis:7-alpine")`).
- **Alcance:**
  - PostgreSQL real: inicialización de `DefaultDatabaseFactory`, ejecución de migraciones Flyway (`V1__init_health_check.sql`), consultas con Exposed DSL y `isHealthy()`.
  - Redis real: `DefaultRedisCacheStore` (`set` con TTL, `get`, expiración, `delete`, `ping`) y Pub/Sub en `DefaultRedisRoomEventBroadcaster`.

---

## 2. Comandos Gradle

| Comando | Descripción | Requiere Docker |
| :--- | :--- | :---: |
| `./gradlew ktlintCheck` | Verifica formato y estilo Kotlin (ktlint). | No |
| `./gradlew ktlintFormat` | Corrige automáticamente formato Kotlin. | No |
| `./gradlew test` | Ejecuta pruebas unitarias y de endpoints locales (`src/test/kotlin`). | No |
| `./gradlew integrationTest` | Ejecuta pruebas de integración con Testcontainers (`src/integrationTest/kotlin`). | Sí |
| `./gradlew koverVerify` | Verifica que la cobertura de líneas sea **>= 80%**. | No |
| `./gradlew check` | Ejecuta `ktlintCheck`, `test`, `integrationTest` y validaciones configuradas. | Sí |

### Desarrollo con `miscompras-shared-core` local
Si tienes el repositorio `../miscompras-shared-core` en tu máquina, puedes añadir `-PuseLocalCore=true` a cualquier comando:
```bash
./gradlew ktlintCheck check koverVerify -PuseLocalCore=true
```
