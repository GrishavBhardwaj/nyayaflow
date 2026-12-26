# Milestone 7: progress on 24 December 2026 (not finished)

AI-assisted draft. No lawyer has reviewed any case, answer or result. Synthetic cases only.

| Measure | Result | Comment |
|---|---|---|
| Cases | 32 (target 30) | 14 new. Answers worked by hand before the engine ran |
| Checklist and last dates, confirmed facts | 32 of 32 cases match | Same person wrote the answers and the engine |
| Reading, Sonnet | 322 of 324 details | 7 cases |
| Reading, Haiku | 1360 of 1407 details (96.7%) | All 32 cases. Posting date left blank in 30. Lawyer named as sender in 9 replies. Cheque number blank on 5 |
| Checklist from uncorrected readings, Sonnet | 68 of 68 outcomes, 26 of 26 dates | 6 cases |
| Name test, Sonnet | Same answer on 7 of 7 issues in all four copies | One case. Too few to conclude anything |
| Arguments, Haiku | 0 of 4 cases finished | One answer refused in each case for breaking a format rule. One retry was started, then stopped at the plan limit |
| Law quotes in those unfinished rounds | 128 of 129 word for word | Only shows the quote exists, not that it supports the point |
| Citation support, missed defences, critic | Not measured for the new cases | Needs finished rounds |

Raw results: `evals/recorded-haiku/`, `evals/results/`. Unfinished rounds: `evals/results/partial/`.

## To do later
1. Argue a few cases with Sonnet: DL-2026-019, GG-2026-032, GG-2026-022, then DL-2026-027 if the plan allows. Start with `bash evals/copy.sh up`,
   load and fill them with `ARGUE=start`, then `bash evals/work.sh argue <case>`. It stops at the plan limit.
2. Run the name test on more cases (`evals/names.mjs`, `evals/work.sh names`). Only GG-2026-006 is done.
3. Fix `evals/report.mjs`: it counts points not yet checked as stopped, and fails on unfinished rounds.
4. Read the arguments against `evals/argument-key.json` and check a sample of citations by hand.
5. Back up the main database, then rebuild the main app so it has the "Other paper" type, and load the 14 new cases.
6. Write the final evaluation report. Update CLAUDE.md and docs/architecture.html.
7. Ask a lawyer to review the law, the 32 answers and the results.
8. First git commit. Needs the user's name and email.

## State when paused
- Agents are back on Sonnet, as the main app records them. Haiku was used only for the results marked Haiku above.
- The main app is still the Milestone 6 build and works as before, with 18 cases.
- The test copy was removed. The unfinished Haiku rounds are kept in `evals/results/partial/`.
