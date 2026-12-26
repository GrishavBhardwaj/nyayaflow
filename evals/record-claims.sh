#!/usr/bin/env bash
# Saves what the citation gate and the source checker did with every claim of a case's newest round, for evals/report.mjs.
# Usage: evals/record-claims.sh GG-2026-006 [nyayaflow-test-db-1]
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $1 =~ ^[A-Z0-9-]+$ ]] || { echo "usage: evals/record-claims.sh DL-2026-001 [database container]"; exit 1; }
mkdir -p evals/results/claims
docker exec "${2:-nyayaflow-db-1}" psql -U nyaya_owner nyaya -Atc "
  WITH r AS (SELECT r.id FROM argument_round r JOIN case_file f ON f.id = r.case_id WHERE f.reference = '$1' ORDER BY r.version DESC LIMIT 1)
  SELECT jsonb_pretty(jsonb_build_object(
    'claims', (SELECT jsonb_agg(jsonb_build_object('label', c.label, 'issue', i.issue_no, 'part', coalesce(a.side, 'NEUTRAL'), 'text', c.text, 'blocked', c.blocked, 'whole', c.whole, 'note', c.whole_note,
        'cites', (SELECT jsonb_agg(jsonb_build_object('source', coalesce(s.title || ', ' || p.locator, f.label || ' (' || d.doc_type || ')', 'Check: ' || h.title), 'passage', p.text, 'says', coalesce(x.value, h.summary), 'quote', k.quote, 'matches', k.quote_matches, 'supports', k.supports, 'problem', k.problem, 'note', k.support_note) ORDER BY k.sort_no)
          FROM citation k LEFT JOIN source_passage p ON p.id = k.passage_id LEFT JOIN legal_source s ON s.id = p.source_id LEFT JOIN extracted_field f ON f.id = k.field_id LEFT JOIN document d ON d.id = f.document_id
          LEFT JOIN confirmed_fact x ON x.field_id = k.field_id LEFT JOIN check_result h ON h.id = k.check_id WHERE k.claim_id = c.id)) ORDER BY i.issue_no, c.label)
      FROM claim c LEFT JOIN argument a ON a.id = c.argument_id LEFT JOIN analysis n ON n.id = c.analysis_id JOIN issue i ON i.id = coalesce(a.issue_id, n.issue_id) WHERE i.round_id = (SELECT id FROM r)),
    'critic', (SELECT coalesce(jsonb_agg(jsonb_build_object('kind', kind, 'defence', defence, 'text', text) ORDER BY sort_no), '[]') FROM critic_note WHERE round_id = (SELECT id FROM r)),
    'runs', (SELECT jsonb_agg(jsonb_build_object('stage', stage, 'side', side, 'status', status, 'error', error) ORDER BY created_at) FROM agent_run WHERE round_id = (SELECT id FROM r))))" > "evals/results/claims/$1.json"
echo "$1 claims saved"
