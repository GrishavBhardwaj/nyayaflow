// TEST COPY ONLY. Plays recorded AI answers back into the job folders, step by step, as agents would. No AI is used.
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';
import { gunzipSync } from 'node:zlib';
if (process.env.NYAYA_TEST_COPY !== 'yes') throw new Error('replay-arguments.mjs only runs inside the test copy started by test.sh');

export const rounds = process.env.ROUNDS ?? `/work/evals/${process.env.PLANTED === 'yes' ? 'planted' : 'recorded'}-arguments`;
export const recorded = ref => JSON.parse(readFileSync(`${rounds}/${ref}.json`));
// Which law a step is given depends on search rankings, which differ a little between processors. So the recorded searches are
// swapped for ones that name the passages the recorded answers cite. The search always puts a named passage first.
const named = o => { const s = new Set(); JSON.stringify(o, (k, v) => { for (const x of k === 'ref' ? [v] : k === 'refs' ? v : []) if (!/^[A-Z]{1,2}\d+$/.test(x)) s.add(x); return v; }); return [...s]; };
const library = gunzipSync(readFileSync(new URL('file:///work/backend/src/main/resources/law/library-2026-12.jsonl.gz'))).toString().split('\n').filter(Boolean).map(line => JSON.parse(line));
/** Searches that name these passages, each as long as a search may be. An Act's section is found when written "Section 39 of the ...". */
function queries(names, per) {
  const out = [];
  for (const name of names.map(n => n.replace(/^(.*), (Section [\dA-Z]+)$/, '$2 of the $1'))) {
    const last = out.at(-1);
    if (last && last.length < per && [...last, name].join('; ').length <= 160) last.push(name); else out.push([name]);
  }
  return out.map(q => q.join('; '));
}
// Law every step gets anyway. Asking for it again would use up places.
const rules = () => JSON.parse(readFileSync('/work/prompts/argue/defences.json'));
function always() {
  const d = rules(), ids = [...d.always, ...d.defences.flatMap(x => x.law)];
  return new Set(ids.map(x => x.split(/ (.*)/)).map(([key, at]) => `${library.find(s => s.key === key).title}, ${at}`));
}
function byName(name, steps) {
  const answer = structuredClone(steps[name]), side = name.match(/^(accused|complainant)-research$/)?.[1];
  if (side) {
    const listed = new Set(named(answer.issues));
    const later = named(Object.entries(steps).filter(([k]) => k.startsWith(side + '-') && k !== name).map(([, v]) => v)).filter(x => !listed.has(x));
    answer.searches = queries(later, 3);
    if (answer.searches.length > 4) throw new Error(`${name}: too much law to ask for by name`);
  } else if (name === 'frame') {
    const got = always(), asked = queries(named([steps['accused-research']?.issues, steps['complainant-research']?.issues]).filter(x => !got.has(x)), 2);
    if (asked.length > answer.issues.length * 4) throw new Error('Too much law for the framer to ask for by name');
    // The first issues ask for everything, so that whatever else the later ones find comes after.
    answer.issues.forEach((issue, i) => { issue.searches = i * 4 < asked.length ? asked.slice(i * 4, i * 4 + 4) : [asked[0]]; });
  }
  return answer;
}

/** Which steps to play: those before the judge decides, or the draft order after. */
export async function replay(ref, order = false, jobs = '/work/jobs-test') {
  const { steps } = recorded(ref), left = new Set(Object.keys(steps).filter(s => s.startsWith('order') === order));
  for (let i = 0; i < 240 && left.size; i++) {
    for (const folder of existsSync(`${jobs}/${ref}`) ? readdirSync(`${jobs}/${ref}`) : []) {
      const dir = `${jobs}/${ref}/${folder}`, name = folder.replace(/-[0-9a-f]{8}$/, '');
      if (!left.has(name) || !existsSync(`${dir}/job.json`)) continue;
      const files = readdirSync(dir), heads = files.filter(f => f.startsWith('law-')).flatMap(f => [...readFileSync(`${dir}/${f}`, 'utf8').matchAll(/^=== (\S+) === (.*)$/gm)]);
      const label = v => heads.find(h => h[2].startsWith(v + '. '))?.[1] ?? (() => { throw new Error(`${ref} ${name}: ${v} was not given this time`); })();
      const swap = v => /^[A-Z]{1,2}\d+$/.test(v) ? v : label(v);
      const answer = JSON.parse(JSON.stringify(byName(name, steps)), (k, v) => k === 'ref' ? swap(v) : k === 'refs' ? v.map(swap) : v);
      writeFileSync(`${dir}/opened.log`, [...files.map(f => `2026-12-23T00:00:00Z replay-${folder} Read ${f}`), `2026-12-23T00:00:01Z replay-${folder} Write answer.json`].join('\n') + '\n');
      writeFileSync(`${dir}/answer.json`, JSON.stringify(answer));
      left.delete(name);
    }
    await sleep(500);
  }
  if (left.size) throw new Error(`${ref}: never asked for ${[...left].join(', ')}`);
}
