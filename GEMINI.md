# GEMINI.md — Estatuto Normativo de Agentes (`miscompras-backend-srv`)

Este documento es de **cumplimiento obligatorio** para todo agente de IA y desarrollador que modifique el repositorio `miscompras-backend-srv`. Cualquier cambio que viole estas reglas debe ser rechazado antes de hacer commit o abrir PR.

---

## 1. Principios de Arquitectura y SOLID / DIP

1. **Inversión de Dependencias (DIP) obligatoria:**
   - Todo servicio, puerto de infraestructura, repositorio, broadcaster o cargador de configuración **debe** exponerse mediante una `interface` pública y una implementación nombrada `Default<Nombre>` (ejemplo: `EnvConfigLoader` -> `DefaultEnvConfigLoader`, `CacheStore` -> `DefaultRedisCacheStore`, `TokenService` -> `DefaultJwtTokenService`).
   - Las rutas HTTP/SSE y casos de uso **solo** dependen de interfaces inyectadas mediante Koin; nunca instancian implementaciones concretas directamente.
2. **Cero `object` singletons para servicios o estado mutable:**
   - Está estrictamente prohibido usar `object` para servicios, clientes de base de datos, clientes Redis, configuración global o estado compartido.
   - Todo ciclo de vida singleton o factory se gestiona exclusivamente en los módulos de Koin (`di/`).
   - Se permite `object` únicamente para tablas de Exposed (`object SystemMetadataTable : Table(...)`), constantes puras sin estado o `companion object` con constantes/factories de datos inmutables.
3. **Motor Ktor CIO:**
   - Este servicio utiliza **Ktor Server CIO** (`ktorLibs.server.cio`). No reemplazar por Netty salvo decisión arquitectónica explícita aprobada.
4. **Catálogos de dependencias:**
   - Todas las dependencias y plugins de Ktor se resuelven a través de `ktorLibs` (`io.ktor:ktor-version-catalog` en `settings.gradle.kts`).
   - El resto de dependencias del proyecto se declaran exclusivamente en `gradle/libs.versions.toml` utilizando BOMs cuando existan.
5. **Validación y Verificación SOLID obligatoria:**
   - Antes de cerrar cualquier PR o versión, verificar cumplimiento de **SRP, OCP, LSP, ISP y DIP** sobre clases nuevas o modificadas:
     - Cero implementaciones concretas (`class` con lógica de negocio o estado) dentro de `:contracts` (solo interfaces, DTOs/records inmutables, enums y `sealed interface`).
     - Cero acoplamiento estático hacia `companion object` o implementaciones concretas de clases hermanas (extraer políticas/helpers detrás de interfaces).
     - Segregar interfaces cuando una implementación lance `UnsupportedOperationException` (LSP/ISP) y evitar `when` cerrados sobre tipos abiertos (OCP).
   - **Límite estricto de tamaño:** ningún archivo en `src/main` ni `contracts/src/main` puede superar las **600 líneas** (verificable en auditoría/test de fronteras).

---

## 2. Frontera Zero-Knowledge E2EE

1. **El backend es un relé/almacén Zero-Knowledge:**
   - Todo payload cifrado de usuario viaja encapsulado en `EncryptedEnvelope` (proveniente de `:shared-models`).
   - **Prohibido** intentar descifrar, inspeccionar, transformar, indexar o inferir el contenido en texto plano de `EncryptedEnvelope`.
2. **Cero fugas en logs, métricas y errores:**
   - Nunca loguear el cuerpo de `EncryptedEnvelope`, tokens JWT (`Authorization`), cookies, `X-Client-Attestation`, secretos de entorno ni payloads completos de requests sensibles.
   - `CallLogging` debe filtrar headers sensibles y rutas ruidosas de healthcheck.
   - `StatusPages` nunca debe filtrar stack traces ni mensajes internos de base de datos/Redis al cliente en `ApiErrorResponse`.

---

## 3. Integración con `miscompras-shared-core`

El backend consume los artefactos de `com.miscompras.core` publicados en GitHub Packages (o mediante composite build local `-PuseLocalCore=true`):

| Módulo | Dónde se puede importar | Regla |
| :--- | :--- | :--- |
| `:shared-models` | Cualquier capa (rutas, DTOs, plugins, servicios) | DTOs, `ApiErrorResponse`, `DomainException`, `EncryptedEnvelope`, `RoomEvent`, `RoomEventEnvelope`, `createCoreJson()`. |
| `:shared-contracts` | Servicios, casos de uso, rutas y tests | Interfaces y contratos de dominio puro. |
| `:shared-domain` | **ÚNICAMENTE** en `di/SharedCoreModule.kt` (Composition Root de Koin) | Las implementaciones `Default*` de `:shared-domain` se enlazan contra sus interfaces de `:shared-contracts` solo en Koin. Ninguna ruta ni servicio puede importar `:shared-domain` directamente. |

### Regla "Shared-Core First" por Versión (Backend + Mobile vs. Solo Servidor)

En cada nueva versión o iteración que introduzca o modifique contratos, modelos, respuestas HTTP, eventos SSE, códigos de error, headers o políticas puras, se debe aplicar obligatoriamente esta frontera para eliminar redundancia entre Backend y Mobile:

1. **Punto de control previo (Auditoría de Frontera `X → Y`):**
   - Antes de escribir código en cualquier nueva versión que cree o modifique respuestas HTTP, eventos SSE, enums, códigos de error, headers o políticas puras, presentar una tabla breve de **Auditoría de Frontera Core vs. Backend** confirmando qué va a `miscompras-shared-core` y qué se queda en `backend/:contracts`.
2. **Frontera estricta dentro de `miscompras-shared-core` (Backend + Mobile):**
   - `:shared-models`: únicamente entidades/modelos de dominio compartidos, value objects y enums portables KMP (`@Serializable`, solo tipos estándar Kotlin `String`, `Long` epochMs, `Int`, `Boolean`; prohibido `java.util.*` y `java.time.*`).
   - `:shared-contracts`: todos los DTOs de red (`*Request`, `*Response`, `*Dto`), envelopes/payloads de eventos SSE, paginación por secuencia (`SequencePageRequest`/`SequencePageResult`), valores de `ApiErrorCode` y constantes de protocolo (`ApiHeaders`, `ApiLimits`, `ApiRoutes`).
   - `:shared-domain`: políticas puras de validación o ciclo de vida que Mobile también necesite evaluar antes de enviar requests (sin I/O ni frameworks).
3. **Prohibido mover a `miscompras-shared-core` (permanece en `backend/:contracts` o módulo principal):**
   - Puertos de infraestructura (`*Repository`, `*Service` internos, `TransactionRunner`, `DatabaseProvider`, `CachePort`, `IdempotencyStore`, `RealtimePublisherPort`, `TokenService`, `HealthCheckPort`, `ClockProvider`, `IdGenerator`).
   - Configuración de servidor (`AppConfig`, `JwtConfig`, `CorsConfig`, `RateLimitConfig`, `BackendFeatureFlag`).
   - Campos privados o secretos de servidor (`tokenHash`, `jti`, `AuthenticatedPrincipalPayload`, `actorUserId` en comandos internos, mapeos de `SQLException`).
   - **Excepción operativa:** respuestas de endpoints puramente de infraestructura/observabilidad (`/health/live`, `/health/ready`, métricas internas) que Mobile no consume permanecen en el backend.
4. **Flujo por versión, Breaking Changes y CI:**
   - Prohibido duplicar en `backend/:contracts` tipos que pertenezcan a `miscompras-shared-core`.
   - Definir primero los contratos compartidos nuevos en `miscompras-shared-core` (bump `MINOR` si añade contratos públicos nuevos; `HOTFIX` para ajustes/reglas internos sin nuevos contratos).
   - Retrocompatibilidad: en `0.x` se permiten ajustes limpios documentados en `CHANGELOG.md`; desde `1.0.0` en adelante, cambios aditivos + `@Deprecated` o `MAJOR` con versión de ruta (`/v2`).
   - `-PuseLocalCore=true` está permitido únicamente en desarrollo local; **prohibido abrir PR o promover a `develop`/`staging`/`main`** sin que la versión requerida de `com.miscompras.core` resuelva desde GitHub Packages.
5. **Clases Kotlin planas / POJOs con lógica pura compartida:**
   - Toda clase Kotlin plana (POJO/record, value object, mapper, validador o política pura) cuya lógica y contrato **sean compartidos (o estén diseñados para compartirse en red) con Mobile u otros clientes** y no dependan de infraestructura ni secretos del backend **debe** residir en `miscompras-shared-core` (`:shared-models`, `:shared-contracts` o `:shared-domain`) y consumirse desde allí en lugar de duplicarse en el BFF.
   - Las utilidades o políticas Kotlin puras estrictamente internas del BFF (p. ej. parsers de `.env`, `VersionInfo` del servicio, `FlagRevisionHasher`) permanecen en el BFF.

---

## 4. Versionado Estricto (`MAJOR.MINOR.HOTFIX`) y Changelog

1. **Fuente única de verdad de versión:** `version=<MAJOR>.<MINOR>.<HOTFIX>` en `gradle.properties` (ejemplo: `0.1.0`).
   - Formato obligatorio: tres enteros no negativos separados por punto (`^\d+\.\d+\.\d+$`), sin sufijos `-SNAPSHOT` en ramas protegidas.
2. **Sincronización con `CHANGELOG.md`:**
   - Todo cambio que incremente la versión debe documentarse bajo `[Unreleased]` durante desarrollo y promoverse a su sección `[X.Y.Z] - YYYY-MM-DD` antes de pasar a `staging`/`main`.
   - En GitHub Actions (`validate-branch-flow.yml` y `validate-version-bump.yml`), todos los PRs hacia `develop`, `staging` y `main` validan el flujo de ramas, el formato `MAJOR.MINOR.HOTFIX`, `CHANGELOG.md` y la disponibilidad del tag `vX.Y.Z`.
3. **Flujo de ramas obligatorio:**
   - `feature/*`, `fix/*`, `chore/*`, `docs/*`, `refactor/*` -> PR hacia `develop`.
   - `develop` -> PR de promoción hacia `staging`.
   - `staging` -> PR de promoción hacia `main` (dispara `release-tag.yml` para generar el tag anotado `vX.Y.Z` y GitHub Release automáticamente; este backend **no** publica artefactos Maven).
   - `hotfix/*` -> PR de emergencia hacia `main` (seguido de back-merge `main -> staging -> develop`).

---

## 5. Seguridad, Secretos y Configuración Fail-Fast

1. **Cero secretos hardcodeados:**
   - Prohibido escribir credenciales, contraseñas de DB/Redis, `JWT_SECRET`, `GPR_KEY` o tokens en código fuente, `application.yaml`, `Dockerfile` o workflows.
   - En `Dockerfile`, `ARG GPR_USER` y `ARG GPR_KEY` solo pueden existir en la etapa `builder` y jamás copiarse ni exponerse en la etapa `runtime`.
2. **Validación Fail-Fast al arranque:**
   - Toda configuración proviene de variables de entorno validadas por `EnvConfigLoader` (`DefaultEnvConfigLoader`) antes de iniciar el servidor.
   - Si falta una variable obligatoria o su formato es inválido (puerto fuera de rango, `JWT_SECRET` demasiado corto, `APP_ENV` desconocido, URLs vacías), la aplicación debe abortar el arranque inmediatamente con un mensaje claro sin exponer valores secretos.

---

## 6. Estándar de Calidad y Testing

- Formateo obligatorio con **ktlint** (`./gradlew ktlintCheck`).
- Cobertura mínima verificada con **Kover** (`./gradlew koverVerify` >= 80%).
- Pirámide de tests definida en `TESTING.md` (Kotest + MockK, `testApplication` + `ktor-client-sse`, Koin `verify()`, Testcontainers para PostgreSQL y Redis).
- Ningún endpoint de negocio debe omitir autenticación JWT ni rate limiting cuando aplique.

---

## 7. Concurrencia, Coroutines y Prohibición de `runBlocking`

1. **Prohibición estricta de `runBlocking` en código base:**
   - **`runBlocking` está permitido únicamente en tests** (`src/test`, `src/integrationTest`, `contracts/src/test`).
   - **Prohibido** usar `runBlocking` en código de producción (`src/main`, `contracts/src/main`). Si una API o lifecycle síncrono parece requerir bloqueo, **detenerse y consultar el approach asíncrono** con el usuario antes de implementar.
2. **Asincronía nativa (`suspend`, `Flow`, `Channel`) sobre código bloqueante:**
   - Cuando una librería o driver cuente con soporte asíncrono/reactivo/no bloqueante (Lettuce `async().await()`, Ktor CIO, coroutines `Flow` / `Channel` acotados), **debe** usarse la API asíncrona en lugar de wrappers bloqueantes.
   - En lecturas de hot path sobre el event loop de Ktor CIO donde el contrato sea síncrono, usar estructuras lock-free en memoria (ej. `ConcurrentHashMap` L1) con *write-behind* asíncrono en `CoroutineScope` supervisado y acotado.
   - Para I/O **JDBC** inherentemente bloqueante, aislar en un `CoroutineDispatcher` acotado al tamaño del pool (`Dispatchers.IO.limitedParallelism(maxPoolSize)`) propagando `MDCContext()`, con bloques transaccionales no-`suspend` en el adaptador JDBC (dejando abierta la futura fábrica JDBC ↔ R2DBC) y relanzando siempre `CancellationException`.
3. **Lifecycle y Shutdown seguro:**
   - Drenar scopes y streams activos en `ApplicationStopping` antes de cerrar clientes y pools en `ApplicationStopped`.
   - **Nunca** acceder a propiedades `by lazy` durante `close()` sin comprobar `Lazy.isInitialized()`.

---

## 8. Baseline de Toolchain: Gradle 9.8.1 y Kotlin 2.5.0

1. **Gradle 9.8.1:**
   - Todas las tareas custom deben usar `tasks.register(...)`, ser 100 % compatibles con Configuration Cache y no usar APIs removidas en Gradle 9 (`project.exec`/`project.javaexec` ni referencias a `project` dentro de `doLast`; usar tareas `Exec` o `ExecOperations` + `Provider`/`Property`).
   - Dependencias y plugins declarados únicamente vía `gradle/libs.versions.toml`.
2. **Kotlin 2.5.0 (K2):**
   - Exhaustividad en `sealed interface`/`enum`, `AutoCloseable` de stdlib para teardown uniforme, y cero warnings de compilación nuevos (parámetros o imports sin usar).
