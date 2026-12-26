// TEST COPY ONLY. Plays recorded AI answers back into the job folders, step by step, as agents would. No AI is used.
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';
if (process.env.NYAYA_TEST_COPY !== 'yes') throw new Error('replay-arguments.mjs only runs inside the test copy started by test.sh');

export const rounds = process.env.ROUNDS ?? `/work/evals/${process.env.PLANTED === 'yes' ? 'planted' : 'recorded'}-arguments`;
export const recorded = ref => JSON.parse(readFileSync(`${rounds}/${ref}.json`));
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
      const answer = JSON.parse(JSON.stringify(steps[name]), (k, v) => k === 'ref' ? swap(v) : k === 'refs' ? v.map(swap) : v);
      writeFileSync(`${dir}/opened.log`, [...files.map(f => `2026-12-23T00:00:00Z replay-${folder} Read ${f}`), `2026-12-23T00:00:01Z replay-${folder} Write answer.json`].join('\n') + '\n');
      writeFileSync(`${dir}/answer.json`, JSON.stringify(answer));
      left.delete(name);
    }
    await sleep(500);
  }
  if (left.size) throw new Error(`${ref}: never asked for ${[...left].join(', ')}`);
}
