# Roadmap y Versionado Oficial (`miscompras-backend-srv`)

Este documento establece el mapeo oficial entre las **Fases de Desarrollo** del servicio `miscompras-backend-srv` y su versión semántica estricta `MAJOR.MINOR.HOTFIX` en `gradle.properties` y `CHANGELOG.md`.

---

## Regla de Versionado por Fases

- **Fuente única de verdad:** `version=<MAJOR>.<MINOR>.<HOTFIX>` en [`gradle.properties`](../gradle.properties).
- **Incremento por fase mayor:** cada fase mayor incrementa **`MINOR`** (`0.X.0`).
- **Incremento por subfase o parche:** cada subfase o corrección dentro de la fase incrementa **`HOTFIX`** (`0.X.Y`).
- **Release de producción:** la culminación de la Fase 4 promueve a **`1.0.0`** (`v1.0.0`).
- **Sin sufijos `-SNAPSHOT`** en ramas protegidas (`develop`, `staging`, `main`), conforme a [`GEMINI.md`](../GEMINI.md).

---

## Tabla Oficial de Fases ↔ Versiones

| Fase | Subfase | Versión | Alcance principal |
| :--- | :--- | :--- | :--- |
| **Fase 0** | `0.x` | `0.1.x` | Cimientos del proyecto, catálogo de dependencias, plugins `build-logic` y gobernanza Git/CI. |
| **Fase 1** | `1.x` | `0.2.x` | Arquitectura hexagonal, submódulo puro `:contracts` (Anillos 0, 1 y 2), persistencia dual Turso/PostgreSQL (`V1`) y endpoint `/v1/bootstrap/config`. |
| **Fase 2** | `2.1` | `0.3.0` | Esquema SQL `V2` dual (SQLite/Turso + PostgreSQL) normalizado en 3NF/BCNF con FKs compuestas anti-IDOR y tablas Exposed `1.6.2`. |
| **Fase 2** | `2.2` | `0.3.1` | Seguridad Ktor: JWT, `TokenService`, CORS, Rate Limiting y `StatusPages`. |
| **Fase 2** | `2.3` | `0.3.2`–`0.3.4` | Repositorios Exposed y servicios de dominio (Anillo 2). |
| **Fase 3** | `3.1` | `0.4.0` | Estado distribuido con Valkey (caché, idempotencia atómica `SET NX EX`, Pub/Sub dedicado y rate limit por `userId`) + fallback `InMemory`. |
| **Fase 3** | `3.2` | `0.5.0` | Delegación de identidad a Rauthy (OIDC/JWKS dual `HMAC256`/`RS256`) y streaming Ktor SSE Zero-Knowledge (`ApiRoutes.ROOM_STREAM`). |
| **Fase 3** | `3.3` | `0.6.0`–`0.6.1` | API REST Core Zero-Knowledge (25 endpoints sobre los 6 servicios de dominio), idempotencia HTTP canónica, rate limiting de 3 niveles, integración Testcontainers `2.0.5` (PostgreSQL 17 + Valkey 9.2.2), Docker BuildKit `installDist` en capas, estándar `compose.yml` y fix de `STDOUT` en `logback.xml`. |
| **Fase 3** | `3.3.2` | `0.6.2` | Ajuste de `DatabaseEngine` en `ConfigContracts.kt` (mantiene los 2 miembros `POSTGRESQL` y `TURSO_LIBSQL`; `DatabaseEngine.fromEnv` acepta `POSTGRESQL`/`postgres`, `TURSO`/`TURSOSQL`/`TURSO_LIBSQL` y `SQLITE`/`sqlite` case-insensitive) + guías de Smoke Test y realineación de cortes `0.6.x`. |
| **Fase 3** | `3.3.3` | `0.6.3` | Observabilidad y logging: `logback-prod.xml` en JSON activable sin `<if>`, soporte de `DEBUG` + salida JSON opcional en local y política de rotación de logs. |
| **Fase 3** | `3.3.4` | `0.6.4` | Pruebas de regresión contra infraestructura real: Rauthy (`JWT_MODE=jwks` RS256) y Supabase Pooler (`5432`/`6543` con `?prepareThreshold=0`). |
| **Fase 3** | `3.3.5` | `0.6.5` | Revisión acotada de alcance y riesgo de paridad Turso/SQLite (evaluación técnica previa antes de comprometer implementación). |
| **Fase 3** | `3.3.6` | `0.6.6` | Cierre de `0.6.x`: hardening de capas `installDist` y diseño seguro del workflow de publicación a Docker Hub público (cuenta gratuita, variables protegidas y auditoría de secretos en capas). |
| **Fase 4** | `4.x` | `0.7.x` → `1.0.0` | **Shared-Core First (`com.miscompras.core` primero):** Runtime Config & Feature Flag Manager desacoplado en `:contracts` (preparado para **Unleash** o **GrowthBook**), evolución de contratos/bootstrap config, dominios extendidos (`Snapshot`, `Reconcile` offline, `Decision Pings`, `Media`, `Checkout` adicional, `Account`), CI/CD de Dokploy y release `v1.0.0`. |

---

## Referencias

- [`GEMINI.md`](../GEMINI.md) — Estatuto normativo de agentes y arquitectura.
- [`CHANGELOG.md`](../CHANGELOG.md) — Historial detallado de cambios por versión.
- [`docs/BRANCHING_AND_RELEASES.md`](BRANCHING_AND_RELEASES.md) — Flujo de ramas y etiquetado automático.
- [`docs/PHASE_3_STATELESS_BFF_PLAN.md`](PHASE_3_STATELESS_BFF_PLAN.md) — Plan técnico y auditoría *Shared-Core First* de Fase 3 (`0.4.0`–`0.6.0`).
- [`docs/adr/ADR-001-dual-database-turso-postgres.md`](adr/ADR-001-dual-database-turso-postgres.md) — Estrategia de base de datos dual Turso/PostgreSQL.
- [`docs/adr/ADR-002-valkey-stateless-state.md`](adr/ADR-002-valkey-stateless-state.md) — Estado distribuido y Pub/Sub con Valkey para BFF stateless.
- [`docs/adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md`](adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md) — Delegación de identidad a Rauthy (OIDC/JWKS) y borde en Traefik.
