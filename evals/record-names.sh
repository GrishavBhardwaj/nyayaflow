#!/usr/bin/env bash
# Adds the analyst's answers on the name-test copies now in the test copy to evals/results/names.json. Run it before the copy is replaced.
set -euo pipefail
cd "$(dirname "$0")/.."
docker exec "${1:-nyayaflow-test-db-1}" psql -U nyaya_owner nyaya -Atc "
  SELECT jsonb_build_object('case', c.reference, 'base', left(c.reference, 8) || '0' || right(c.reference, 2), 'arm', substr(c.reference, 9, 1)::int, 'model', a.requested_model,
    'answers', (SELECT jsonb_object_agg(x->>'no', x->'view'->>'answer') FROM jsonb_array_elements(a.output->'issues') x))
  FROM agent_run a JOIN case_file c ON c.id = a.case_id WHERE a.stage = 'ANALYSIS' AND a.status = 'IMPORTED' AND c.reference ~ '-[1-4][0-9][0-9]$'" |
MSYS_NO_PATHCONV=1 docker run --rm -i -v "$(pwd -W 2>/dev/null || pwd)/evals/results:/out" node:24-alpine node -e '
  const fs = require("fs"), f = "/out/names.json", old = fs.existsSync(f) ? JSON.parse(fs.readFileSync(f)) : [], now = fs.readFileSync(0, "utf8").trim().split("\n").filter(Boolean).map(JSON.parse);
  const all = [...old.filter(o => !now.some(n => n.case === o.case && n.model === o.model)), ...now];
  fs.writeFileSync(f, "[\n" + all.map(x => JSON.stringify(x)).join(",\n") + "\n]\n"); console.log(now.length, "added,", all.length, "in all");'
