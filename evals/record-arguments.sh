#!/usr/bin/env bash
# Saves every AI step for one case (arguments, source checks, analysis, critic, draft order) and the judge's entries, so tests and demos can replay them without a Claude plan.
# Law labels are swapped for the passage's name, because labels can change when the library grows.
# Usage: evals/record-arguments.sh GG-2026-006 [nyayaflow-test-db-1]
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $1 =~ ^[A-Z0-9-]+$ ]] || { echo "usage: evals/record-arguments.sh DL-2026-001 [database container]"; exit 1; }
export MSYS_NO_PATHCONV=1
mkdir -p evals/recorded-arguments
judge=$(docker exec "${2:-nyayaflow-db-1}" psql -U nyaya_owner nyaya -Atc "
  SELECT jsonb_build_object('findings', (SELECT jsonb_agg(jsonb_build_object('no', i.issue_no, 'response', f.response, 'answer', f.answer, 'finding', f.finding, 'reason', f.reason) ORDER BY i.issue_no) FROM finding f JOIN issue i ON i.id = f.issue_id WHERE f.id = ANY (d.finding_ids)), 'decision', jsonb_build_object('outcome', d.outcome, 'reason', d.reason))
  FROM case_decision d JOIN argument_round r ON r.id = d.round_id JOIN case_file c ON c.id = r.case_id WHERE c.reference = '$1' AND decision_stands(d.id) ORDER BY r.version DESC LIMIT 1")
docker exec "${2:-nyayaflow-db-1}" psql -U nyaya_owner nyaya -Atc "
  SELECT jsonb_build_object('name', coalesce(lower(a.side) || '-', '') || lower(a.stage), 'model', a.requested_model, 'answer', a.output,
    'law', (SELECT coalesce(jsonb_object_agg(e.key, s.title || ', ' || p.locator), '{}') FROM jsonb_each(a.refs) e JOIN source_passage p ON p.id = (e.value->>'id')::uuid JOIN legal_source s ON s.id = p.source_id WHERE e.value->>'kind' = 'LAW'))
  FROM agent_run a JOIN argument_round r ON r.id = a.round_id JOIN case_file c ON c.id = r.case_id
  WHERE c.reference = '$1' AND a.status = 'IMPORTED' AND r.version = (SELECT max(version) FROM argument_round WHERE case_id = c.id) ORDER BY a.created_at" |
docker run --rm -i -v "$(pwd -W 2>/dev/null || pwd)/evals/recorded-arguments:/out" node:24-alpine node -e '
  const runs = require("fs").readFileSync(0, "utf8").trim().split("\n").map(JSON.parse), steps = {};
  for (const r of runs) steps[r.name] = JSON.parse(JSON.stringify(r.answer), (k, v) => k === "ref" ? r.law[v] ?? v : k === "refs" ? v.map(x => r.law[x] ?? x) : v);
  const judge = JSON.parse(process.argv[2] || "null");
  require("fs").writeFileSync("/out/" + process.argv[1] + ".json", JSON.stringify({ about: "Real answers from " + runs[0].model + ", recorded for replay. Not reviewed by a lawyer.", ...(judge ? { judge } : {}), steps }, null, 1) + "\n");
  console.log(process.argv[1], Object.keys(steps).length, "steps recorded");' "$1" "$judge"
