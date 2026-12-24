# Evolución del Build y Plugins de `miscompras-shared-core` (Fases 0.1 – 0.3)

Este documento registra por fases la configuración de dependencias, seguridad, acceso a GitHub Packages y el diseño de los plugins Gradle en `build-logic/` que desacoplan el versionado del backend (`miscompras-backend-srv`) del versionado de la librería compartida (`miscompras-shared-core`).

---

## Fase 0.1 — Dependencias, Seguridad y Acceso a GitHub Packages

### Stack base y remediación de dependencias
El proyecto utiliza **Gradle 9.8.1**, **Java 21** y dos catálogos separados: `ktorLibs` (`io.ktor:ktor-version-catalog:3.6.3`) en `settings.gradle.kts` para todo Ktor, y `gradle/libs.versions.toml` para el resto de librerías:

| Componente | Versión objetivo / actual | Notas de seguridad y arquitectura |
| :--- | :--- | :--- |
| Kotlin + `kotlin-bom` | `2.5.0` | Toolchain JVM 21 y alineación de stdlib/serialization. |
| Ktor Server | `3.6.3` (`ktorLibs`) | Motor **CIO** (`ktorLibs.server.cio`) como estándar del servicio. |
| Exposed (`exposed-bom`) | `1.6.2` | DSL + JDBC + `kotlin-datetime` + JSONB. |
| PostgreSQL JDBC (`pgjdbc`) | `42.7.15` | Driver actualizado sin vulnerabilidades conocidas. |
| HikariCP / Flyway | `7.1.0` / `13.15.0` | Pool JDBC y migraciones SQL versionadas. |
| Lettuce Redis + Netty BOM | `7.9.0.RELEASE` / `4.2.22.Final` | Cliente reactivo + corrutinas con `implementation(platform(libs.netty.bom))` alineando todos los módulos transitivos de Netty (`netty-resolver-dns`, `netty-codec-dns`, etc.). |
| Logging | `logback-classic` `1.6.10` + `kotlin-logging` `8.0.7` | Logback nativo + `kotlinx-coroutines-slf4j` (sin dependencias transitivas heredadas de encoders legacy). |
| Koin (`koin-bom`) | `4.2.2` | Composition Root DIP. |
| Calidad y Tests | ktlint `15.0.1`, Kover `0.9.11`, Kotest `6.3.0`, MockK `1.14.13`, Testcontainers `2.0.5` | Verificación estática (cero warnings en Gradle 9.8.1), cobertura >= 80% y pruebas con contenedores reales. |

### Acceso a GitHub Packages y manejo de credenciales
El consumo de `com.miscompras.core:shared-{models,contracts,domain}` se resuelve desde:
```text
https://maven.pkg.github.com/<owner>/miscompras-shared-core
```
- **En local (desarrollo):** configura `gpr.owner`, `gpr.user` y `gpr.key` (PAT con `read:packages`) en `~/.gradle/gradle.properties` (nunca commitear secretos en el `gradle.properties` del repositorio).
- **En CI (GitHub Actions):** usa `GITHUB_REPOSITORY_OWNER` (o `vars.GPR_OWNER`) y `GITHUB_ACTOR`/`GITHUB_TOKEN` (o secretos `GPR_USER`/`GPR_KEY`).
- **En Docker / Dokploy:** pasa `GPR_OWNER`, `GPR_USER`, `GPR_KEY` (y opcionalmente `CORE_VERSION`) como **Build Args** exclusivamente en la etapa `builder`, inyectados inline al comando `RUN ./gradlew --no-daemon installDist` (nunca en `ENV` ni en la etapa `runtime`).

---

## Fase 0.2 — Desacoplamiento de Versiones y Plugin Inicial en `build-logic`

En la Fase 0.2 se extrajo toda la lógica repetitiva de repositorios y consumo de `miscompras-shared-core` a un **composite build** `build-logic/` (`pluginManagement { includeBuild("build-logic") }`) compatible con **Gradle 9.8.1** y **Configuration Cache**:

1. **Separación de versiones:**
   - `version` en `gradle.properties` identifica únicamente el ciclo de vida del servicio (`miscompras-backend-srv`).
   - `miscompras-core` en `gradle/libs.versions.toml` identifica la versión por defecto de `com.miscompras.core`.
2. **Plugin A — `com.miscompras.core.repositories` (`Plugin<Settings>`):**
   - Registra `GitHubPackages` en `dependencyResolutionManagement.repositories` limitado con `content { includeGroup("com.miscompras.core") }`.
   - Resuelve `owner` en orden `gpr.owner` -> `GPR_OWNER` -> `GITHUB_REPOSITORY_OWNER` (normalizado a minúsculas) y falla con mensaje explícito si falta y `useLocalCore` no está activo.
   - Si `-PuseLocalCore=true`, ejecuta `includeBuild(localCorePath)` (default `../miscompras-shared-core`, configurable con `-PlocalCorePath`).
3. **Plugin B — `com.miscompras.core.consumer` (`Plugin<Project>`):**
   - Agrega automáticamente `implementation` de `shared-models`, `shared-contracts` y `shared-domain` según las banderas `includeModels`, `includeContracts`, `includeDomain`.
   - Aplica `resolutionStrategy.eachDependency` únicamente cuando `requested.group == "com.miscompras.core"`, evaluando `providers` fuera del bloque de ejecución para mantener compatibilidad con Configuration Cache.

---

## Fase 0.3 — Personalización DSL y Jerarquía de Resolución del Core

En la Fase 0.3 se añade la propiedad `coreVersion: Property<String>` en la extensión DSL `miscomprasCore` y se establece una **jerarquía estricta de 3 niveles** para resolver la versión de `com.miscompras.core` sin afectar jamás la versión propia del backend ni otras librerías.

### Jerarquía de precedencia (3 niveles)

| Prioridad | Origen | Cómo se configura | Comportamiento si está vacío / ausente |
| :---: | :--- | :--- | :--- |
| **Nivel 1** | Bloque DSL `miscomprasCore` en `build.gradle.kts` | `miscomprasCore { coreVersion.set("0.1.0") }` | Si es nulo o blanco, delega automáticamente al Nivel 2. |
| **Nivel 2** | Gradle Property / Variable de entorno | `core.version=0.1.0` en `gradle.properties`, `-Pcore.version=0.1.0` en CLI, o `CORE_VERSION=0.1.0` en Docker/Dokploy | Si `core.version` está vacío, intenta `CORE_VERSION`; si ambos están vacíos, delega al Nivel 3. |
| **Nivel 3 (fallback)** | Catálogo de versiones (`gradle/libs.versions.toml`) | `miscompras-core = "0.1.1"` (o `miscomprasCore.defaultVersion`) | Si tampoco existe, el build falla en configuración con un error descriptivo. |

### Ejemplos prácticos

#### (a) Hotfix solo en el backend sin mover la versión del core
1. Incrementa únicamente `version` en `gradle.properties` (ejemplo: `0.3.0` -> `0.3.1`).
2. Deja `coreVersion` comentado en `build.gradle.kts` y sin `core.version` / `CORE_VERSION`.
3. El backend publica `0.3.1` mientras sigue resolviendo `com.miscompras.core` desde `libs.versions.toml` (`miscompras-core`).

#### (b) Fijar una versión específica del core desde `build.gradle.kts` (Nivel 1)
```kotlin
miscomprasCore {
    coreVersion.set("0.1.0")
}
```
Este valor tiene prioridad absoluta sobre `-Pcore.version`, `gradle.properties`, `CORE_VERSION` y `libs.versions.toml`.

#### (c) Override temporal desde `gradle.properties`, CLI o Dokploy (Nivel 2)
Con `coreVersion` vacío/comentado en `build.gradle.kts`:
```bash
# CLI local (en PowerShell envolver entre comillas "-Pcore.version=0.1.0")
./gradlew dependencyInsight --dependency com.miscompras.core:shared-domain --configuration runtimeClasspath -Pcore.version=0.1.0

# Variable de entorno / Docker / Dokploy
CORE_VERSION=0.1.0 ./gradlew installDist
docker build --build-arg GPR_OWNER=linkfalcon0921 --build-arg GPR_USER=... --build-arg GPR_KEY=... --build-arg CORE_VERSION=0.1.0 .
```

#### (d) Uso por defecto desde `gradle/libs.versions.toml` (Nivel 3)
Con `coreVersion` comentado y sin `core.version` ni `CORE_VERSION`, Gradle resuelve directamente la versión declarada en `gradle/libs.versions.toml` (`miscompras-core = "0.1.1"`).

### Reutilización del plugin `build-logic` en otros proyectos o módulos

1. Copia o incluye `build-logic/` en el `settings.gradle.kts` del proyecto consumidor:
   ```kotlin
   pluginManagement {
       includeBuild("build-logic")
       repositories {
           gradlePluginPortal()
           mavenCentral()
       }
   }
   plugins {
       id("com.miscompras.core.repositories")
   }
   ```
2. Aplica el plugin consumidor en el módulo que necesite el core y filtra solo los artefactos requeridos:
   ```kotlin
   plugins {
       id("com.miscompras.core.consumer")
   }

   miscomprasCore {
       // Ejemplo para un módulo que solo consume contratos y modelos:
       includeModels.set(true)
       includeContracts.set(true)
       includeDomain.set(false)
       // coreVersion.set("0.1.1") // Opcional (Nivel 1)
   }
   ```

---

## Gobernanza de Ramas y Releases (`develop -> staging -> main`)

La promoción por ambientes y el etiquetado automático (`vX.Y.Z`) están gobernados por los workflows modulares en `.github/workflows/` (`validate-branch-flow.yml`, `validate-version-bump.yml`, `auto-pr.yml`, `promote-to-staging.yml`, `promote-to-main.yml` y `release-tag.yml`), alineados con `miscompras-shared-core` y sin jobs de empaquetado ni despliegue en esta fase. Consulta la guía completa en [docs/BRANCHING_AND_RELEASES.md](BRANCHING_AND_RELEASES.md).
