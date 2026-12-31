#!/usr/bin/env bash
# ==============================================================================
# miscompras-backend-srv — Post-deploy Smoke Test Script (STG)
# ==============================================================================
# Usage:
#   BASE_URL=https://api.stg.miscompras.example.com ./scripts/smoke-stg.sh
#
# Optional flags:
#   CHECK_RAUTHY=true      Verify /v1/auth/rauthy/login, /register, /exchange
#   CHECK_ANONYMOUS=true   Verify /v1/auth/anonymous responds 200 or 503
#   SMOKE_JWT=<bearer>     Verify authenticated GET /v1/rooms -> 200 (never logged)
# ==============================================================================

set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
BASE_URL="${BASE_URL%/}"
CHECK_RAUTHY="${CHECK_RAUTHY:-false}"
CHECK_ANONYMOUS="${CHECK_ANONYMOUS:-false}"
SMOKE_JWT="${SMOKE_JWT:-}"

echo "[smoke-stg] Target: ${BASE_URL}"

assert_status() {
  local expected="$1"
  local actual="$2"
  local label="$3"
  if [[ "${actual}" != "${expected}" ]]; then
    echo "[smoke-stg] FAIL: ${label} (expected HTTP ${expected}, got ${actual})" >&2
    exit 1
  fi
  echo "[smoke-stg] PASS: ${label} -> HTTP ${actual}"
}

# 1. Liveness
LIVE_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" "${BASE_URL}/health/live")
assert_status "200" "${LIVE_STATUS}" "GET /health/live"

# 2. Readiness (PostgreSQL + Valkey)
READY_BODY=$(mktemp)
trap 'rm -f "${READY_BODY}"' EXIT
READY_STATUS=$(curl -sS -o "${READY_BODY}" -w "%{http_code}" "${BASE_URL}/health/ready")
assert_status "200" "${READY_STATUS}" "GET /health/ready"
if ! grep -q '"status":"UP"' "${READY_BODY}"; then
  echo "[smoke-stg] FAIL: /health/ready body does not report status UP" >&2
  exit 1
fi

# 3. Bootstrap config (Feature Flags + Quotas)
BOOT_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" "${BASE_URL}/v1/bootstrap/config")
assert_status "200" "${BOOT_STATUS}" "GET /v1/bootstrap/config"

# 4. Protected route rejects unauthenticated caller with 401
UNAUTH_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" "${BASE_URL}/v1/rooms")
assert_status "401" "${UNAUTH_STATUS}" "GET /v1/rooms (unauthenticated)"

# 5. Optional Rauthy OIDC BFF checks
if [[ "${CHECK_RAUTHY}" == "true" ]]; then
  LOGIN_HEADERS=$(mktemp)
  LOGIN_STATUS=$(curl -sS -D "${LOGIN_HEADERS}" -o /dev/null -w "%{http_code}" "${BASE_URL}/v1/auth/rauthy/login")
  assert_status "302" "${LOGIN_STATUS}" "GET /v1/auth/rauthy/login"
  if ! grep -qi 'code_challenge_method=S256' "${LOGIN_HEADERS}"; then
    rm -f "${LOGIN_HEADERS}"
    echo "[smoke-stg] FAIL: /v1/auth/rauthy/login redirect missing PKCE code_challenge_method=S256" >&2
    exit 1
  fi
  rm -f "${LOGIN_HEADERS}"

  REG_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" "${BASE_URL}/v1/auth/rauthy/register")
  assert_status "302" "${REG_STATUS}" "GET /v1/auth/rauthy/register"

  EXCH_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" \
    -X POST "${BASE_URL}/v1/auth/rauthy/exchange" \
    -H "Content-Type: application/json" \
    -d '{"code":"invalid-smoke-handoff-code"}')
  assert_status "401" "${EXCH_STATUS}" "POST /v1/auth/rauthy/exchange (invalid code)"
fi

# 6. Optional anonymous auth probe
if [[ "${CHECK_ANONYMOUS}" == "true" ]]; then
  ANON_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" \
    -X POST "${BASE_URL}/v1/auth/anonymous" \
    -H "Content-Type: application/json" \
    -d '{"device_installation_id":""}')
  if [[ "${ANON_STATUS}" != "400" && "${ANON_STATUS}" != "503" ]]; then
    echo "[smoke-stg] FAIL: POST /v1/auth/anonymous expected 400 or 503, got ${ANON_STATUS}" >&2
    exit 1
  fi
  echo "[smoke-stg] PASS: POST /v1/auth/anonymous probe -> HTTP ${ANON_STATUS}"
fi

# 7. Optional authenticated check (token never echoed)
if [[ -n "${SMOKE_JWT}" ]]; then
  AUTH_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" \
    -H "Authorization: Bearer ${SMOKE_JWT}" \
    "${BASE_URL}/v1/rooms")
  assert_status "200" "${AUTH_STATUS}" "GET /v1/rooms (authenticated)"
fi

echo "[smoke-stg] ALL CHECKS PASSED"
