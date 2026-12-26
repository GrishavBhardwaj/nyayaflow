#!/usr/bin/env bash
# Runs every check without using AI: backend (real Postgres), web unit tests, and full cases in a browser.
# Everything lives in its own compose project, so it never touches the demo data.
# `test.sh --keep` skips the tests and leaves all 32 cases filled in from their answer keys at http://localhost:8099.
# `test.sh --stop` removes that copy.
set -uo pipefail
cd "$(dirname "$0")"
export JOBS_DIR=./jobs-test WEB_PORT=${TEST_PORT:-8099} DB_OWNER_PASSWORD=local-owner-only DB_APP_PASSWORD=local-app-only DEMO_PASSWORD=${DEMO_PASSWORD:-test-only} COMPOSE_PROFILES=
[ "${1:-}" = --keep ] && export DEMO_PASSWORD=nyaya-demo-2026
dc() { docker compose -p nyayaflow-test -f docker-compose.yml -f docker-compose.test.yml "$@"; }
tools() { dc run --rm -T -e PLANTED="${PLANTED:-}" -e NYAYA_TEST_COPY=yes -e APP_URL=http://nyayaflow-test-web-1 tools sh -c "cp -r /work/cases/*.mjs /work/e2e/* . && $1"; }
# The app writes job files as its own user, so on Linux only it can delete them.
clean() { dc exec -T backend sh -c 'rm -rf /jobs/*' >/dev/null 2>&1; dc --profile tools down -v --remove-orphans >/dev/null 2>&1; rm -rf jobs-test; }
[ "${1:-}" = --stop ] && { clean; echo "Test copy removed"; exit 0; }
[ "${1:-}" = --keep ] || trap clean EXIT
clean; mkdir -p jobs-test logs-test && chmod 777 jobs-test
dc --profile tools build -q || exit 1            # the web image runs its unit tests while building
if [ "${1:-}" = --keep ]; then
  all=${CASES:-$(cd cases && ls -d ??-*/ | tr -d / | tr '\n' ' ')}
  dc up -d --wait backend web >/dev/null 2>&1 && tools "node load.mjs $all && node fill.mjs $all" && echo "Open http://localhost:$WEB_PORT. Remove it with: test.sh --stop"
  exit
fi
dc up -d --wait db >/dev/null 2>&1 || exit 1
dc exec -T db createdb -U nyaya_owner unit
dc run --rm -T backend-test > logs-test/backend.log 2>&1 & unit=$!
( dc up -d --wait backend web && tools 'node load.mjs GG-2026-002 DL-2026-001 DL-2026-009 GG-2026-010 GG-2026-006 GG-2026-004 DL-2026-005 && SKIP_JUDGE=yes node fill.mjs DL-2026-009 GG-2026-010 GG-2026-006 GG-2026-004 DL-2026-005 && { npx playwright test || { echo PAGE AT FAILURE; cat test-results/*/error-context.md; exit 1; }; }' ) > logs-test/browser.log 2>&1 & e2e=$!
wait $unit; a=$?; wait $e2e; b=$?
[ $a = 0 ] && echo "PASS backend ($(grep "Tests run" logs-test/backend.log | tail -1 | sed "s/.*Tests/Tests/"))" || { echo "FAIL backend"; grep -E "ERROR|FAIL|expected" logs-test/backend.log | head -40; }
grep -hoE "^(SEARCH|CITATIONS)[: ].*(place [0-9]+|wrong)$" logs-test/backend.log | sed 's/^/     /'
[ $b = 0 ] && echo "PASS browser ($(grep -oE "[0-9]+ passed" logs-test/browser.log))" || { echo "FAIL browser"; tail -60 logs-test/browser.log; }
echo "PASS web unit tests (run while building)"
exit $((a + b))
