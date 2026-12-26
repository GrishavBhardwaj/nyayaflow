#!/usr/bin/env bash
# The separate copy of the app used for evaluation with real agents (http://localhost:8099, the same copy test.sh uses, so do not run test.sh meanwhile).
#   evals/copy.sh up                                   start it empty
#   evals/copy.sh run "VAR=x node fill.mjs CASE ..."   run a script in it, as the demo clerk
set -uo pipefail
cd "$(dirname "$0")/.."
export JOBS_DIR=./jobs-test WEB_PORT=8099 DB_OWNER_PASSWORD=local-owner-only DB_APP_PASSWORD=local-app-only DEMO_PASSWORD=nyaya-demo-2026 COMPOSE_PROFILES=
dc() { docker compose -p nyayaflow-test -f docker-compose.yml -f docker-compose.test.yml "$@"; }
case "${1:-}" in
  up) dc --profile tools down -v --remove-orphans >/dev/null 2>&1; rm -rf jobs-test; mkdir -p jobs-test; chmod 777 jobs-test; dc --profile tools build -q && dc up -d --wait backend web >/dev/null 2>&1 && echo "Empty copy at http://localhost:8099" ;;
  run) MSYS_NO_PATHCONV=1 dc run --rm -T -e NYAYA_TEST_COPY=yes -e APP_URL=http://nyayaflow-test-web-1 tools sh -c "cp -r /work/cases/*.mjs /work/evals/names.mjs . && $2" 2>&1 | grep -v "Container " ;;
  *) echo 'usage: evals/copy.sh up | run "command"'; exit 1 ;;
esac
