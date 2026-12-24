# Flujo de Ramas, Versionado y Releases (`miscompras-backend-srv`)

Este documento define las reglas de gobernanza de ramas, versionado estricto (`MAJOR.MINOR.HOTFIX`), promoción por ambientes y etiquetado automático en `main`, alineadas con `miscompras-shared-core`.

> **Alcance de esta fase:** Los workflows activos en `.github/workflows/` gobiernan exclusivamente ramas, versiones, promoción y tagging en `main`. Los jobs de compilación/empaquetado (`installDist`, `publish`), Docker y despliegue continuo (Dokploy) se integrarán en la fase de despliegue.

---

## 1. Cadena de Ramas (`develop -> staging -> main`)

```mermaid
flowchart LR
    Work["feature/*, fix/*, chore/*, docs/*, refactor/*"] -->|"PR (Squash and merge)"| Dev["develop"]
    Dev -->|"PR automático (Merge commit)"| Stg["staging"]
    Stg -->|"PR automático + aprobación (Merge commit)"| Main["main"]
    Main -->|"push event"| Tag["release-tag.yml -> tag vX.Y.Z + GitHub Release"]
    Hotfix["hotfix/*"] -->|"PR emergencia (Merge commit)"| Main
    Main -.->|"Back-merge sync"| Stg
    Stg -.->|"Back-merge sync"| Dev
```

### Transiciones permitidas (`validate-branch-flow.yml`)

| Rama destino (`base`) | Ramas origen permitidas (`head`) | Estrategia de merge |
| :--- | :--- | :--- |
| `develop` | `feature/*`, `fix/*`, `chore/*`, `docs/*`, `refactor/*`, `staging` *(back-merge)* | **Squash and merge** *(Merge commit para back-merge)* |
| `staging` | `develop`, `main` *(back-merge)* | **Merge commit** |
| `main` | `staging`, `hotfix/*` | **Merge commit** |

Cualquier otro cruce de ramas es rechazado automáticamente por `validate-branch-flow.yml`.

---

## 2. Versionado Estricto (`MAJOR.MINOR.HOTFIX`) y `CHANGELOG.md`

- **Fuente única de verdad:** `version=<MAJOR>.<MINOR>.<HOTFIX>` en `gradle.properties` (tres enteros no negativos, sin sufijos `-SNAPSHOT`).
- **Validación automática (`validate-version-bump.yml`):**
  - En PRs hacia `develop`: exige incremento estricto (`HEAD > develop`) cuando cambian rutas de código o build (`src/`, `contracts/`, `build-logic/`, `build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`). Para PRs puros de documentación o gobernanza (`.github/`, `docs/`), el incremento es opcional.
  - En promociones `develop -> staging` y `staging -> main`: permite igualdad si la versión ya fue incrementada en `develop`, pero exige siempre la sección `## [<version>]` en `CHANGELOG.md`. Al promover cambios de código/build hacia `main`, bloquea si el tag `v<version>` ya existe en `origin`.
  - En `hotfix/* -> main`: exige incremento estricto (`HEAD > main`), sección `## [<version>]` en `CHANGELOG.md` y que el tag `v<version>` no exista en `origin`.
  - En back-merges (`main -> staging`, `staging -> develop`): permite igualdad para sincronizar hotfixes sin bloqueos.

---

## 3. Catálogo de Workflows Activos (`.github/workflows/`)

| Workflow | Disparador | Función |
| :--- | :--- | :--- |
| `validate-branch-flow.yml` | `pull_request` (`develop`, `staging`, `main`) | Bloquea cualquier transición de ramas fuera de la política `develop -> staging -> main` + hotfix/back-merge. |
| `validate-version-bump.yml` | `pull_request` (`develop`, `staging`, `main`) | Valida `MAJOR.MINOR.HOTFIX`, progresión de versión, sección `## [<version>]` en `CHANGELOG.md` y disponibilidad del tag `v<version>`. |
| `auto-pr.yml` | `push` (`feature/**`, `fix/**`, `chore/**`, `docs/**`, `refactor/**`, `hotfix/**`) | Crea o actualiza automáticamente el PR hacia `develop` (o hacia `main` para `hotfix/*`). |
| `promote-to-staging.yml` | `push` a `develop` / `workflow_dispatch` | Crea o actualiza el PR de promoción `develop -> staging`. |
| `promote-to-main.yml` | `push` a `staging` / `workflow_dispatch` | Crea o actualiza el PR de promoción `staging -> main`. |
| `release-tag.yml` | `push` a `main` | Lee `version` desde `gradle.properties`, extrae las notas de `CHANGELOG.md`, crea + pushea el tag anotado `v<version>` y crea el GitHub Release (sin build de paquetes ni deploy). |

---

## 4. Configuración de GitHub (`PROMOTION_TOKEN` y Branch Protection)

### 4.1 Token recomendado para PRs automáticos (`PROMOTION_TOKEN`)
En GitHub Actions, los PRs creados con `GITHUB_TOKEN` no disparan workflows `on: pull_request`. Para que `auto-pr.yml`, `promote-to-staging.yml` y `promote-to-main.yml` ejecuten automáticamente `validate-branch-flow.yml` y `validate-version-bump.yml`:
1. Crea un **Fine-grained PAT** con permisos `Contents: Read` y `Pull requests: Read and write` sobre `miscompras-backend-srv`.
2. Guárdalo en **Settings → Secrets and variables → Actions** como `PROMOTION_TOKEN`.
3. Si no se configura, los workflows hacen fallback automático a `GITHUB_TOKEN`.

### 4.2 Reglas de Branch Protection recomendadas

| Regla | `develop` | `staging` | `main` |
| :--- | :---: | :---: | :---: |
| Require a pull request before merging | Sí | Sí | Sí |
| Required approvals | 0 *(o 1 en equipo)* | 1 | 1 *(Auditor Humano)* |
| Dismiss stale pull request approvals | Opcional | Sí | Sí |
| Required status checks | `Validate Branch Flow`, `Validate Version Bump` | `Validate Branch Flow`, `Validate Version Bump` | `Validate Branch Flow`, `Validate Version Bump` |
| Require branches to be up to date | Sí | Sí | Sí |
| Allowed merge methods | **Squash and merge** *(+ Merge commit para back-merge)* | **Merge commit** | **Merge commit** |
| Restrict force pushes & deletions | Sí | Sí | Sí |

---

## 5. Sincronización de Ramas en Local y Remoto

```bash
# Traer estado actualizado del remoto y limpiar referencias obsoletas
git fetch --all --prune

# Asegurar que main, staging y develop estén actualizadas en local
git switch main    && git pull --ff-only origin main
git switch staging && git pull --ff-only origin staging
git switch develop && git pull --ff-only origin develop

# Si alguna rama protegida faltara en remoto, publicarla:
# git push -u origin main staging develop
```
