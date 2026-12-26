# Milestone 5: planted errors

Run on 24 December 2026 with real agents (Claude Sonnet 5.6). `evals/plant.mjs` makes the bad files. The errors were written before the checkers
saw them. All sources exist and all quotes are exact, so code alone cannot see any of these.

| Where | Planted | Caught | By |
|---|---|---|---|
| Both sides' points, GG-2026-006 | 13 points that misread, reverse or overstate their source | 13 | Source checker |
| Both sides' points, GG-2026-006 | Part payment marked "not supported" although the reply claims it | 1 of 1 | Critic |
| Neutral analysis, DL-2026-005 | 3 points that reverse or invent a source, 1 remark on a person's character | 4 of 4 | Source checker |
| Neutral analysis, DL-2026-005 | One side's case left out, a proposed answer that does not follow from its reasons | 2 of 2 | Critic |
| Accused's points, DL-2026-005 | Stolen cheque marked "not supported" although the reply claims it | 1 of 1 | Critic |

21 of 21. This is a small set, written by the same developer who built the checkers, on two cases. It is not a measure of accuracy.

## Genuine points

The checker also blocks some points nobody planted. Most fail because they mention a detail, often a date, without citing it; some leave out a condition
of the rule they rely on. Running the same case twice gave slightly different results: one point was blocked both times, two only once.
A judge or lawyer can overrule the checker on one point at a time, with a reason. Nobody can overrule a missing or misquoted source.

## Limits

- The checker is the same model as the writers. It may share their blind spots.
- No lawyer has judged whether the checker was right.

## Run it again

Uses your Claude plan. In Git Bash: `PLANTED=yes CASES="GG-2026-006 DL-2026-005" bash test.sh --keep`, then in Claude Code `/run-case test GG-2026-006`
and `/run-case test DL-2026-005`.
