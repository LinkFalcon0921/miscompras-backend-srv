#!/usr/bin/env bash
set -euo pipefail

BASE_BRANCH="${1:?Usage: generate-pr-body.sh <base-branch> <head-branch>}"
HEAD_BRANCH="${2:?Usage: generate-pr-body.sh <base-branch> <head-branch>}"

VERSION="$(grep -E '^version=' gradle.properties | cut -d'=' -f2 | tr -d '\r')"

cat <<EOF
## Promotion: \`${HEAD_BRANCH}\` -> \`${BASE_BRANCH}\`

- **Version (\`gradle.properties\`):** \`${VERSION}\`
- **Source Branch:** \`${HEAD_BRANCH}\`
- **Target Branch:** \`${BASE_BRANCH}\`

### Commits included
$(git log --no-merges --pretty=format:'- %h %s (%an)' "origin/${BASE_BRANCH}..origin/${HEAD_BRANCH}" || true)

### Checklist
- [ ] \`gradle.properties\` version follows \`MAJOR.MINOR.HOTFIX\`
- [ ] \`CHANGELOG.md\` is updated
- [ ] CI checks pass on \`develop\`
EOF
