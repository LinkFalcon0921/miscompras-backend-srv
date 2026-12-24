#!/usr/bin/env bash
set -euo pipefail

BASE_BRANCH="${1:?BASE_BRANCH is required}"
HEAD_BRANCH="${2:?HEAD_BRANCH is required}"
OUTPUT_FILE="${3:-pr_body.md}"
STRATEGY_NOTE="${4:-}"

git fetch origin "${BASE_BRANCH}" "${HEAD_BRANCH}" --quiet || git fetch origin "${BASE_BRANCH}" --quiet

BASE_REF="origin/${BASE_BRANCH}"
if git show-ref --verify --quiet "refs/remotes/origin/${HEAD_BRANCH}"; then
  HEAD_REF="origin/${HEAD_BRANCH}"
else
  HEAD_REF="HEAD"
fi

VERSION="$(grep -E '^version=' gradle.properties | head -n1 | cut -d'=' -f2 | tr -d '[:space:]')"
COMMIT_COUNT="$(git rev-list --count "${BASE_REF}..${HEAD_REF}")"
COMMIT_LIST="$(git log --no-merges --pretty=format:"- \`%h\` %s (%an)" "${BASE_REF}..${HEAD_REF}")"
if [[ -z "${COMMIT_LIST}" ]]; then
  COMMIT_LIST="$(git log --merges --pretty=format:"- \`%h\` %s (%an)" "${BASE_REF}..${HEAD_REF}")"
fi
if [[ -z "${COMMIT_LIST}" ]]; then
  COMMIT_LIST="_Sin commits nuevos._"
fi

DIFF_STAT="$(git diff --stat "${BASE_REF}...${HEAD_REF}" || true)"
NAME_STATUS="$(git diff --name-status "${BASE_REF}...${HEAD_REF}" || true)"

REPO_PATH="${GITHUB_REPOSITORY:-LinkFalcon0921/miscompras-backend-srv}"
COMPARE_URL="https://github.com/${REPO_PATH}/compare/${BASE_BRANCH}...${HEAD_BRANCH}"

{
  echo "## Resumen de comparación"
  echo ""
  echo "- **Ramas:** \`${HEAD_BRANCH}\` → \`${BASE_BRANCH}\`"
  echo "- **Versión (\`gradle.properties\`):** \`${VERSION}\`"
  echo "- **Total de commits:** ${COMMIT_COUNT}"
  echo "- **Comparación completa:** ${COMPARE_URL}"
  if [[ -n "${STRATEGY_NOTE}" ]]; then
    echo "- **Estrategia:** ${STRATEGY_NOTE}"
  fi
  echo ""
  echo "## Commits incluidos"
  echo ""
  echo "${COMMIT_LIST}"
  echo ""
  echo "### Checklist"
  echo "- [ ] \`gradle.properties\` cumple \`MAJOR.MINOR.HOTFIX\`"
  echo "- [ ] \`CHANGELOG.md\` actualizado con la versión correspondiente"
  echo "- [ ] Checks de gobernanza (\`Validate Branch Flow\`, \`Validate Version Bump\`) en verde"
  echo ""
  echo "<details>"
  echo "<summary>Ver archivos modificados</summary>"
  echo ""
  echo "### Resumen estadístico (\`git diff --stat\`)"
  echo '```text'
  if [[ -n "${DIFF_STAT}" ]]; then
    echo "${DIFF_STAT}"
  else
    echo "Sin diferencias."
  fi
  echo '```'
  echo ""
  echo "### Estado por archivo (\`git diff --name-status\`)"
  echo '```text'
  if [[ -n "${NAME_STATUS}" ]]; then
    echo "${NAME_STATUS}"
  else
    echo "Sin diferencias."
  fi
  echo '```'
  echo ""
  echo "</details>"
} > "${OUTPUT_FILE}"
