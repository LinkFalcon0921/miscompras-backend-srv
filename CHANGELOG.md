# Changelog

Todos los cambios notables de `miscompras-backend-srv` se documentan en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y el versionado cumple la regla estricta `MAJOR.MINOR.HOTFIX` definida en `GEMINI.md` y sincronizada con `gradle.properties`.

## [Unreleased]

## [0.1.0] - 2026-12-23

### Added
- Documentación normativa y operativa inicial: `GEMINI.md`, `ARCHITECTURE.md`, `DEPLOYMENT.md`, `TESTING.md`, `CHANGELOG.md`, `.env.example` y `README.md`.
- Configuración base de Gradle `9.8.1`, Kotlin `2.5.0`, Java `21`, `ktorLibs` (Ktor 3.x CIO) y catálogo `gradle/libs.versions.toml` con BOMs (Koin, Exposed, Testcontainers, Kotest), ktlint, Kover (`>= 80%`) y soporte de `miscompras-shared-core` vía GitHub Packages o `-PuseLocalCore=true`.
- Arquitectura SOLID/DIP base:
  - `EnvConfigLoader` / `DefaultEnvConfigLoader` con validación fail-fast al arranque.
  - Composition Root en Koin (`configModule`, `sharedCoreModule`, `databaseModule`, `redisModule`, `securityModule`).
  - Plugins modulares de Ktor: `Serialization`, `Logging` (`CallId` + `CallLogging`), `Cors`, `RateLimiting` (`ForwardedHeaders`, `DefaultHeaders`, buckets `default`/`auth`/`mutations`), `StatusPages`, `Security` (`auth-jwt` + `TokenService`) y `Sse` (`RoomEventBroadcaster`).
  - Infraestructura de persistencia y caché: `DatabaseFactory` / `DefaultDatabaseFactory` (HikariCP + Flyway + Exposed + `V1__init_health_check.sql`) y `CacheStore` / `DefaultRedisCacheStore` (Lettuce).
  - Rutas de infraestructura: `/health/live`, `/health/ready`, `/api/v1/system/ping` y `/api/v1/system/sse-ping`.
- Configuración de logging con Logback + Logstash encoder (texto en `local`, JSON estructurado en `staging`/`production`).
- Infraestructura de contenedores y CI/CD: `Dockerfile` multi-etapa, `.dockerignore`, `docker-compose.yml` y workflows de GitHub Actions (`auto-pr-to-develop`, `promote-to-staging`, `promote-to-master`, `ci`, `prepare-release-tag`, `auto-tag-on-merge`, `.github/release.yml`).
