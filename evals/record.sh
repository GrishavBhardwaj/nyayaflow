#!/usr/bin/env bash
# Saves the AI answers of a case from the running app, so tests can replay them and score.mjs can mark them.
cd "$(dirname "$0")/.."
[[ $1 =~ ^[A-Z0-9-]+$ ]] || { echo "usage: evals/record.sh DL-2026-001 [database container]"; exit 1; }
mkdir -p "${OUT:-evals/recorded}/$1"
docker exec "${2:-nyayaflow-db-1}" psql -U nyaya_owner nyaya -At -F $'\t' -c "SELECT d.original_name, r.output FROM agent_run r JOIN document d ON d.id = r.document_id JOIN case_file c ON c.id = r.case_id WHERE c.reference = '$1' AND r.status = 'IMPORTED'" |
while IFS=$'\t' read -r name output; do printf '%s\n' "$output" > "${OUT:-evals/recorded}/$1/$name.json"; echo "$1/$name"; done
