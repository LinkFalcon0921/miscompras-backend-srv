## Descripción
<!-- Resume brevemente qué cambia este PR y por qué. -->

## Tipo de cambio
- [ ] `feat`: Nueva funcionalidad / contrato / endpoint
- [ ] `fix`: Corrección de bug
- [ ] `docs`: Documentación
- [ ] `refactor` / `test` / `ci` / `chore`

## Checklist de Calidad (Obligatorio)
- [ ] Respeta SOLID/DIP y la frontera Zero-Knowledge E2EE (`GEMINI.md`, sin secretos ni payloads sensibles en logs/commits).
- [ ] `./gradlew ktlintCheck` pasa localmente en verde (y pruebas/cobertura cuando aplica).
- [ ] `gradle.properties` cumple `MAJOR.MINOR.HOTFIX` y se incrementó si hay cambios de código/build.
- [ ] `CHANGELOG.md` está actualizado con los cambios (y sección `## [X.Y.Z]` lista antes de `staging`/`main`).
- [ ] Los checks `Validate Branch Flow` y `Validate Version Bump` pasan en verde.
