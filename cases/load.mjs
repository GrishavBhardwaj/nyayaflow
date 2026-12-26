// Puts the synthetic cases into a running app, through its normal sign-in and upload. Names on the command line limit it.
import { readFileSync, readdirSync } from 'node:fs';
const base = process.env.APP_URL ?? 'http://web', only = process.argv.slice(2), cases = process.env.CASES_ROOT ?? '/work/cases';
let cookies = {};
async function call(path, init = {}) {
  const res = await fetch(base + '/api' + path, { ...init, headers: { ...init.headers, cookie: Object.entries(cookies).map(([k, v]) => `${k}=${v}`).join('; '), 'X-XSRF-TOKEN': cookies['XSRF-TOKEN'] ?? '' } });
  for (const c of res.headers.getSetCookie()) { const [k, v] = c.split(';')[0].split('='); cookies[k] = v; }
  return res;
}
await call('/csrf');
if ((await call('/login', { method: 'POST', body: new URLSearchParams({ username: 'clerk', password: process.env.DEMO_PASSWORD }) })).status !== 204) throw new Error('Sign-in failed');
await call('/csrf');
for (const ref of readdirSync(cases).filter(d => /^[A-Z]{2}-/.test(d) && (!only.length || only.includes(d)))) {
  const c = JSON.parse(readFileSync(`${cases}/${ref}/case.json`));
  const made = await call('/cases', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ reference: ref, title: c.title, courtId: c.court, synthetic: true }) });
  if (made.status === 409) { console.log(ref, 'already loaded'); continue; }
  if (!made.ok) throw new Error(`${ref}: ${made.status} ${await made.text()}`);
  for (const d of c.documents) {
    const form = new FormData();
    form.set('type', d.type); form.set('file', new Blob([readFileSync(`${cases}/${ref}/${d.file}`)]), d.file);
    const up = await call(`/cases/${ref}/documents`, { method: 'POST', body: form });
    if (!up.ok) throw new Error(`${ref}/${d.file}: ${up.status} ${await up.text()}`);
  }
  console.log(ref, c.documents.length, 'papers loaded');
}
