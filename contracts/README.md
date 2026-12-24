# `:contracts` — Módulo de Contratos Arquitectónicos de `miscompras-backend-srv`

Este submódulo concentra de forma unificada los **contratos puros de arquitectura** (interfaces, interfaces selladas, clases de valor inmutables, enums y excepciones tipadas de frontera) que desacoplan el núcleo del backend de cualquier librería, motor de base de datos o proveedor de infraestructura concreto.

---

## 1. Propósito

- **Inversión de Dependencias (DIP) y Segregación de Interfaces (ISP):** el módulo principal (`miscompras-backend-srv`) y sus casos de uso dependen únicamente de abstracciones definidas aquí.
- **Portabilidad multi-motor sin reescritura:** permite iniciar el proyecto sobre **Turso (SQLite/libSQL)** por eficiencia operativa y costos en desarrollo, y habilitar **PostgreSQL** (con réplicas de lectura y rotación) como segunda implementación sin alterar rutas, casos de uso ni contratos.
- **Frontera Zero-Knowledge E2EE:** todo dato de usuario cifrado sigue transitando mediante `EncryptedEnvelope` (`com.miscompras.core:shared-models`) sin inspección de contenido en claro.

---

## 2. Catálogo de Paquetes y Contratos (`com.miscompras.backend.contracts`)

| Paquete | Contratos incluidos | Responsabilidad |
| :--- | :--- | :--- |
| `common` | `BackendDomainException`, `ContractResult<T, E>`, `InfrastructureError`, `ClockProvider`, `IdGenerator` | Errores de dominio mapeables a `ApiErrorResponse`, resultados tipados sin excepciones de proveedor, taxonomía de fallos de infraestructura y primitivas deterministas de tiempo/IDs. |
| `health` | `HealthStatus` (`Healthy`, `Degraded`, `Unhealthy`), `ComponentHealth`, `HealthCheckable` | Contrato segregado de observabilidad y *readiness* reutilizable por persistencia, caché y realtime. |
| `config` | `AppEnvironment`, `DatabaseEngineConfig` (`Turso`, `Postgres`), `CacheEngineConfig` (`Redis`, `InMemory`), `JwtConfig`, `CorsConfig`, `RateLimitConfig`, `AppConfig`, `ConfigValidationException`, `EnvConfigLoader` | Modelo inmutable de configuración y puerto fail-fast agnóstico al motor de DB/caché. |
| `persistence` | `DatabaseLifecycle`, `MigrationReport`, `TransactionRunner`, `TransactionScope`, `TransactionMode` (`ReadWrite`, `ReadOnlyReplica`), `TransactionIsolation` | Ciclo de vida de base de datos, migraciones y *Unit of Work* con enrutamiento primario/réplica, sin filtrar tipos de Exposed, JDBC, SQLite o libSQL. |
| `cache` | `CacheStore`, `CacheEntryOptions` | Puerto de caché clave-valor distribuido o en memoria (Redis, Valkey, InMemory). |
| `realtime` | `RoomEventBroadcaster`, `BroadcastChannel` (`Room`, `System`) | Puerto de publicación/suscripción de eventos en tiempo real (`RoomEventEnvelope`) sobre SSE u otros transportes. |
| `security` | `TokenService`, `AuthenticatedPrincipalPayload`, `TokenVerificationResult` (`Valid`, `Expired`, `Invalid`) | Emisión y verificación de tokens sin acoplar a librerías JWT/criptográficas concretas. |

---

## 3. Reglas Estrictas de Desarrollo

### Qué SÍ debe contener `:contracts`
- `interface`, `sealed interface`, `sealed class`, `enum class` y `data class` inmutables (`val`).
- Validaciones puras de invariantes de valor en bloques `init` (por ejemplo, TTL positivo, `subject` no vacío, `httpStatus` en `400..599`).
- Tipos de resultados, estados y errores sellados para permitir `when` exhaustivos en tiempo de compilación.
- Tipos compartidos de `com.miscompras.core:shared-models` y `com.miscompras.core:shared-contracts` (consumidos vía `miscomprasCore` con `includeDomain.set(false)`).
- Corrutinas estándar (`kotlinx-coroutines-core`) y tipos temporales estándar (`kotlin.time.Duration`, `kotlinx-datetime`).
- Tests unitarios puros (Kotest) que validen invariantes y comportamiento de los tipos de contrato.

### Qué NO debe contener `:contracts` (Condiciones Prohibidas)
1. **Cero librerías de infraestructura o frameworks:**
   - **Prohibido** importar o depender de Exposed, JDBC (`java.sql.*`), PostgreSQL, Turso/libSQL, SQLite, HikariCP, Flyway, Lettuce/Redis, Ktor, Koin, Auth0 JWT, Logback o Testcontainers.
2. **Cero implementaciones concretas (`Default*`):**
   - Ninguna clase de negocio ni adaptador de infraestructura puede vivir aquí. Todas las implementaciones `Default*` pertenecen al módulo principal (o a futuros módulos de infraestructura dedicados).
3. **Cero `object` singletons con estado mutable o lógica de servicio:**
   - Solo se permiten `data object` inmutables sin estado dentro de jerarquías selladas (`HealthStatus.Healthy`, `TransactionMode.ReadWrite`, `BroadcastChannel.System`) o `companion object` con factories/constantes puras.
4. **Cero acceso a `com.miscompras.core:shared-domain`:**
   - Respetando `GEMINI.md`, `:shared-domain` solo puede importarse en el Composition Root de Koin (`di/SharedCoreModule.kt`).
5. **Cero lógica de descifrado o inspección E2EE:**
   - Los contratos jamás exponen campos en claro de payloads protegidos por `EncryptedEnvelope`.

---

## 4. Evolución Futura (Separación por Dominio / Capacidad)

En esta fase `0.2.x`, todos los contratos se mantienen unificados en `:contracts` para preservar simplicidad mientras el proyecto evoluciona de forma lineal.

La estructura de paquetes está diseñada para que, al crecer el dominio, cada paquete pueda extraerse a su propio submódulo sin romper consumidores:
- `com.miscompras.backend.contracts.persistence` -> futuro `:contracts-persistence`
- `com.miscompras.backend.contracts.cache` -> futuro `:contracts-cache`
- `com.miscompras.backend.contracts.security` -> futuro `:contracts-security`
- Futuros paquetes por dominio (`users`, `rooms`, `sync`, `billing`) -> futuros submódulos por capacidad.

---

## 5. Ejemplo de Consumo (DIP + Koin)

En el módulo principal (`build.gradle.kts`):
```kotlin
dependencies {
    implementation(project(":contracts"))
}
```

Implementación concreta (adaptador en el módulo principal) y registro en Koin:
```kotlin
class DefaultTursoDatabaseLifecycle(
    private val config: DatabaseEngineConfig.Turso,
) : DatabaseLifecycle {
    override val componentName: String = "turso"
    // ...
}

val databaseModule = module {
    single<DatabaseLifecycle> {
        when (val db = get<AppConfig>().database) {
            is DatabaseEngineConfig.Turso -> DefaultTursoDatabaseLifecycle(db)
            is DatabaseEngineConfig.Postgres -> DefaultPostgresDatabaseLifecycle(db)
        }
    }
}
```
