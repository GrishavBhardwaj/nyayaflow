// TEST COPY ONLY. Walks cases to "confirmed" using the answer keys in place of the AI and the person, so later screens can
// be tried without using a Claude plan. It would put false entries in a real audit log, so it refuses to run anywhere else.
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';
// READ=prepare writes the reading jobs and stops, for real agents. READ=done confirms what they read, correcting it to the answer key.
// ARGUE=start starts the arguments and stops, for real agents, even where a recorded round exists.
import { recorded, replay, rounds } from './replay-arguments.mjs';
if (process.env.NYAYA_TEST_COPY !== 'yes') throw new Error('fill.mjs only runs inside the test copy started by test.sh');
const base = process.env.APP_URL + '/api', jobs = '/work/jobs-test', only = process.argv.slice(2), cases = process.env.CASES_ROOT ?? '/work/cases', clerk = {}, judge = {};
async function call(path, body, cookies = clerk) {
  const headers = { cookie: Object.entries(cookies).map(([k, v]) => `${k}=${v}`).join('; '), 'X-XSRF-TOKEN': cookies['XSRF-TOKEN'] ?? '' };
  const form = body instanceof URLSearchParams;
  const res = await fetch(base + path, body ? { method: 'POST', headers: form ? headers : { ...headers, 'content-type': 'application/json' }, body: form ? body : JSON.stringify(body) } : { headers });
  for (const c of res.headers.getSetCookie()) { const [k, v] = c.split(';')[0].split('='); cookies[k] = v; }
  if (!res.ok) throw new Error(`${path}: ${res.status} ${await res.text()}`);
  return res.status === 204 ? null : res.json();
}
for (const [username, jar] of [['clerk', clerk], ['judge', judge]]) { await call('/csrf', null, jar); await call('/login', new URLSearchParams({ username, password: process.env.DEMO_PASSWORD }), jar); await call('/csrf', null, jar); }
const until = async (ref, bad) => { for (let i = 0; i < 600; i++) { const v = await call(`/cases/${ref}`); if (!v.documents.some(d => bad.includes(d.status))) return v.documents; await sleep(500); } throw new Error(`${ref} is stuck`); };
await Promise.all(only.map(async ref => {
  const key = JSON.parse(readFileSync(`${cases}/${ref}/case.json`)).documents, box = [0.1, 0.1, 0.5, 0.2];
  const docs = await until(ref, ['UPLOADED']);
  if (process.env.READ !== 'done') await call(`/cases/${ref}/prepare`, {});
  if (process.env.READ === 'prepare') { console.log(ref, 'ready for real reading agents'); return; }
  const folders = process.env.READ === 'done' ? [] : readdirSync(`${jobs}/${ref}`);
  // Two papers of one type share a folder name, so the page text decides which is which by cheque number.
  const used = new Set();
  for (const folder of folders) {
    const type = folder.replace(/-[0-9a-f]{8}$/, '').toUpperCase().replace('-', '_'), text = readFileSync(`${jobs}/${ref}/${folder}/spans.json`, 'utf8');
    const same = key.filter(k => k.type === type && !used.has(k.file)), pick = same.find(k => text.includes(k.expected.find(e => e.key === 'cheque_number')?.value)) ?? same[0];
    used.add(pick.file);
    // Values come from the answer key. Where a real AI reading was recorded, its position on the page is used, so highlights are true.
    const seen = `/work/evals/recorded/${ref}/${pick.file}.json`, read = existsSync(seen) ? JSON.parse(readFileSync(seen)).fields : [];
    writeFileSync(`${jobs}/${ref}/${folder}/answer.json`, JSON.stringify({ document_language: 'en', suspicious_instructions: [], fields: pick.expected.map(e => { const r = e.value === null ? undefined : read.find(x => x.key === e.key && x.item === e.item && x.value !== null); return { key: e.key, item: e.item, value: e.value, verbatim: r?.verbatim ?? e.value, translation: null, page: e.value === null ? null : r?.page ?? 1, span_ids: r?.span_ids ?? [], box: e.value === null || r?.span_ids?.length ? null : r?.box ?? box, note: r ? 'Value from the answer key, position from a recorded AI reading' : 'Filled from the answer key, not read by AI' }; }) }));
  }
  await until(ref, ['AI_PREPARED']);
  // A person would correct a wrong reading here. The answer key stands in for that person.
  const right = (d, f) => process.env.READ === 'done' ? key.find(k => k.file === d.originalName).expected.find(e => e.key === f.fieldKey && e.item === f.item)?.value ?? null : f.value;
  for (const d of docs) { const { fields, decisions } = await call(`/documents/${d.id}`); for (const x of fields) { if (decisions.some(z => z.fieldId === x.id)) continue; const f = { ...x, value: right(d, x) }; await call(`/fields/${f.id}/decisions`, f.value === null ? { decision: 'NOT_PRESENT', afterVersion: 0 } : { decision: f.value === x.value ? 'CONFIRMED' : 'CORRECTED', value: f.value, page: f.pageNo ?? 1, box: f.box ?? box, afterVersion: 0 }); } }
  await call(`/cases/${ref}/checks`, {});
  if (process.env.ARGUE === 'start') { await call(`/cases/${ref}/arguments`, {}); console.log(ref, 'ready for real arguing agents'); return; }
  if (!existsSync(`${rounds}/${ref}.json`)) { console.log(ref, 'filled and checked'); return; }
  await call(`/cases/${ref}/arguments`, {});
  await replay(ref);
  const { judge: said, steps } = recorded(ref);
  if (!said || !steps.order || process.env.SKIP_JUDGE === 'yes') { console.log(ref, 'filled, checked and argued from recorded AI answers'); return; }
  // Sample entries for the demo, made with the judge's sign-in: one finding at a time, then the decision, then the recorded draft.
  const look = async ok => { for (let i = 0; i < 120; i++) { const v = await call(`/cases/${ref}/analysis`, null, judge); if (ok(v)) return v; await sleep(500); } throw new Error(`${ref}: the analysis did not finish`); };
  const v = await look(x => x.ready);
  for (const x of said.findings) await call(`/cases/${ref}/findings`, { issueId: v.issues.find(i => i.issueNo === x.no).id, response: x.response, answer: x.answer, finding: x.finding, reason: x.reason, afterVersion: 0 }, judge);
  await call(`/cases/${ref}/decision`, { ...said.decision, afterVersion: 0 }, judge);
  await replay(ref, true);
  await look(x => x.orderStep === 'DONE');
  console.log(ref, 'filled, argued, decided with sample findings, and drafted from recorded AI answers');
}));
