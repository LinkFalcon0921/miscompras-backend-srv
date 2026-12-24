# ARCHITECTURE.md — Arquitectura de `miscompras-backend-srv`

## 1. Visión General

`miscompras-backend-srv` es el servicio backend de MisCompras construido sobre **Kotlin 2.5.0**, **Java 21** y **Ktor Server 3.x (motor CIO)**. Está diseñado bajo arquitectura limpia modular, principios SOLID (con énfasis en DIP) y frontera estricta **Zero-Knowledge E2EE**.

```mermaid
flowchart TB
    Client["Clientes (Android / iOS / Web)"]
    Proxy["Reverse Proxy / Dokploy (TLS)"]
    subgraph Backend["miscompras-backend-srv (Ktor CIO)"]
        Plugins["Plugins Ktor<br/>CallId, CallLogging, CORS, ForwardedHeaders,<br/>RateLimit, StatusPages, Auth JWT, SSE, JSON"]
        Routes["Capa HTTP / SSE<br/>HealthRoutes, SystemRoutes, ..."]
        Contracts["Interfaces / Puertos<br/>EnvConfigLoader, TokenService, CacheStore,<br/>DatabaseFactory, RoomEventBroadcaster,<br/>:shared-contracts"]
        Infra["Adaptadores Default*<br/>DefaultEnvConfigLoader, DefaultJwtTokenService,<br/>DefaultDatabaseFactory, DefaultRedisCacheStore,<br/>DefaultRedisRoomEventBroadcaster"]
        DI["Koin Composition Root<br/>configModule, sharedCoreModule,<br/>databaseModule, redisModule, securityModule"]
    end
    PG[("PostgreSQL 16<br/>HikariCP + Flyway + Exposed DSL")]
    Redis[("Redis 7<br/>Lettuce Cache + Pub/Sub SSE")]

    Client --> Proxy --> Plugins --> Routes --> Contracts
    DI -. inyecta .-> Routes
    DI -. registra .-> Infra
    Infra --> PG
    Infra --> Redis
```

---

## 2. Estructura de Paquetes (`com.miscompras.backend`)

```text
src/main/kotlin/com/miscompras/backend/
├── Application.kt                 # Arranque CIO + composición de módulos Ktor
├── config/
│   ├── AppConfig.kt               # Modelo inmutable de configuración + AppEnvironment
│   ├── EnvConfigLoader.kt         # Puerto de carga/validación fail-fast
│   └── DefaultEnvConfigLoader.kt  # Implementación basada en variables de entorno
├── di/
│   ├── ConfigModule.kt            # EnvConfigLoader y AppConfig
│   ├── SharedCoreModule.kt        # Bindings :shared-domain Default* -> :shared-contracts
│   ├── DatabaseModule.kt          # DatabaseFactory
│   ├── RedisModule.kt             # CacheStore y RoomEventBroadcaster
│   ├── SecurityModule.kt          # TokenService
│   └── KoinConfiguration.kt       # Instalación de Koin en Ktor
├── infrastructure/
│   ├── db/
│   │   ├── DatabaseFactory.kt
│   │   └── DefaultDatabaseFactory.kt
│   └── cache/
│       ├── CacheStore.kt
│       └── DefaultRedisCacheStore.kt
├── plugins/
│   ├── Serialization.kt           # ContentNegotiation con createCoreJson()
│   ├── Logging.kt                 # CallId (X-Request-Id) + CallLogging sanitizado
│   ├── Cors.kt                    # Orígenes permitidos + headers custom
│   ├── RateLimiting.kt            # ForwardedHeaders, DefaultHeaders, buckets default/auth/mutations
│   ├── StatusPages.kt             # Mapeo uniforme a ApiErrorResponse
│   ├── Security.kt                # JWT (auth-jwt) + TokenService / DefaultJwtTokenService
│   └── Sse.kt                     # Plugin SSE + RoomEventBroadcaster / DefaultRedisRoomEventBroadcaster
└── routes/
    ├── HealthRoutes.kt            # GET /health/live y GET /health/ready
    └── SystemRoutes.kt            # GET /api/v1/system/ping y GET /api/v1/system/sse-ping
```

---

## 3. Integración con `miscompras-shared-core`

- **Artefactos consumidos:**
  - `com.miscompras.core:shared-models:0.1.0`
  - `com.miscompras.core:shared-contracts:0.1.0`
  - `com.miscompras.core:shared-domain:0.1.0`
- **Resolución:**
  - Por defecto desde GitHub Packages (`https://maven.pkg.github.com/<GPR_OWNER>/miscompras-shared-core`).
  - Desarrollo local opcional con `-PuseLocalCore=true`, que activa `includeBuild("../miscompras-shared-core")` en `settings.gradle.kts`.
- **Aislamiento DIP:**
  - `:shared-domain` solo se importa en `di/SharedCoreModule.kt` para registrar implementaciones `Default*` contra sus interfaces de `:shared-contracts`.
  - La serialización JSON del servidor reutiliza `createCoreJson()` de `:shared-models` para garantizar compatibilidad de contratos entre backend y clientes.

---

## 4. Persistencia: Exposed DSL + Flyway + HikariCP

- **`DatabaseFactory` / `DefaultDatabaseFactory`:**
  1. Inicializa un `HikariDataSource` configurado desde `AppConfig.database` con pool acotado y validación de conexiones.
  2. Ejecuta migraciones **Flyway** (`classpath:db/migration`, comenzando con `V1__init_health_check.sql`) antes de abrir tráfico.
  3. Conecta **Exposed** (`Database.connect(dataSource)`) usando **Exposed DSL** (no DAO) para control explícito de queries, transacciones y JSONB (`exposed-json` + `exposed-kotlin-datetime`).
  4. Expone `isHealthy(): Boolean` ejecutando un `SELECT 1` ligero para `/health/ready` y `close()` para apagado ordenado (`ApplicationStopping`).

---

## 5. Redis: Lettuce (Caché + Pub/Sub SSE)

- **`CacheStore` / `DefaultRedisCacheStore`:**
  - Usa **Lettuce** (`RedisClient` + `StatefulRedisConnection`) con adaptador reactivo a corrutinas (`kotlinx-coroutines-reactive`).
  - Operaciones base: `get(key)`, `set(key, value, ttl)`, `delete(key)` y `ping()` (usado por `/health/ready`).
- **`RoomEventBroadcaster` / `DefaultRedisRoomEventBroadcaster`:**
  - Abstracción sobre canales `room:<roomId>:events` usando conexión dedicada de **Lettuce Pub/Sub** (`StatefulRedisPubSubConnection`).
  - Permite que múltiples réplicas del backend reciban y retransmitan `RoomEventEnvelope` por **Server-Sent Events (SSE)** sin estado local acoplado a una sola instancia.

---

## 6. Manejo de Errores con `StatusPages`

Todas las respuestas de error siguen el contrato único `ApiErrorResponse` de `:shared-models`, incluyendo el `requestId` propagado por `CallId` (`X-Request-Id`):

| Origen del error | Código HTTP | Comportamiento |
| :--- | :---: | :--- |
| `DomainException` | Según subtipo / código de dominio | Mapea código de negocio y mensaje seguro a `ApiErrorResponse`. |
| `SerializationException` / `BadRequestException` / `ContentTransformationException` | `400 Bad Request` | Error `INVALID_PAYLOAD` sin filtrar detalles internos del parser. |
| `401 Unauthorized` | `401` | Token ausente, expirado o inválido (`UNAUTHORIZED`). |
| `403 Forbidden` | `403` | Acceso denegado (`FORBIDDEN`). |
| `429 Too Many Requests` | `429` | Límite de tasa excedido (`RATE_LIMIT_EXCEEDED`). |
| Cualquier `Throwable` no controlado | `500 Internal Server Error` | Se loguea con `requestId` y se responde mensaje genérico (`INTERNAL_ERROR`). |

---

## 7. Observabilidad y Logging

- **Correlación:** `CallId` lee o genera `X-Request-Id` (UUID), lo devuelve en la respuesta y lo inserta en el MDC de SLF4J.
- **Perfiles Logback (`logback.xml`):**
  - `APP_ENV=local`: formato de texto legible en consola.
  - `APP_ENV=staging` o `production`: salida JSON estructurada mediante `logstash-logback-encoder` para ingesta en agregadores de logs.
- **Endpoints de infraestructura:**
  - `GET /health/live`: liveness probe sin dependencias externas (`200 OK`).
  - `GET /health/ready`: readiness probe que verifica PostgreSQL y Redis vía puertos inyectados (`200 OK` o `503 Service Unavailable`).
  - `GET /api/v1/system/ping`: ruta de humo protegida con JWT y Rate Limit (`default`).
  - `GET /api/v1/system/sse-ping`: ruta SSE de humo que emite un `RoomEvent.Heartbeat` envuelto en `RoomEventEnvelope`.
