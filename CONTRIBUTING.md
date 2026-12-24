# Guía de Contribución y Reglas de Commits

## 1. Estrategia de Ramas

El repositorio sigue un flujo estricto basado en Pull Requests (`develop -> staging -> main`):

- `main`: Producción (protegida, solo merges desde `staging` aprobados por el Auditor Humano, o `hotfix/*` en emergencias).
- `staging`: Pre-producción / QA (recibe promociones desde `develop`, o back-merge desde `main`).
- `develop`: Integración continua (recibe PRs desde ramas de trabajo, o back-merge desde `staging`).
- Ramas de trabajo (creadas desde `develop`, salvo `hotfix/*` que sale desde `main`):
  - `feature/<nombre-corto>` — Nuevas funcionalidades, contratos o endpoints.
  - `fix/<nombre-corto>` — Corrección de errores en desarrollo.
  - `refactor/<nombre-corto>` — Refactorización sin cambio funcional.
  - `docs/<nombre-corto>` — Cambios de documentación.
  - `chore/<nombre-corto>` — Mantenimiento, dependencias o gobernanza/CI.
  - `hotfix/<nombre-corto>` — Corrección urgente sobre `main` (requiere back-merge `main -> staging -> develop`).

> **Regla:** Prohibido hacer commits directos a `main`, `staging` o `develop`. Consulta el detalle completo en [docs/BRANCHING_AND_RELEASES.md](docs/BRANCHING_AND_RELEASES.md).

---

## 2. Regla de Commits (Conventional Commits)

Todos los commits deben seguir el formato:

```text
<tipo>(<ámbito opcional>): <descripción breve en imperativo>
```

### Tipos permitidos
- `feat`: Nueva funcionalidad, módulo, contrato o endpoint.
- `fix`: Corrección de un bug.
- `docs`: Cambios en documentación (`README.md`, `GEMINI.md`, `docs/`).
- `test`: Adición o corrección de pruebas.
- `refactor`: Refactorización sin cambio de comportamiento.
- `ci`: Cambios en GitHub Actions o scripts de gobernanza/CI.
- `chore`: Tareas de mantenimiento, dependencias o build.

### Ejemplos
- `feat(contracts): add pure :contracts submodule and README`
- `fix(db): migrate Exposed imports to 1.6.2 jdbc package`
- `ci(governance): align branch flow and release-tag workflows with main`
