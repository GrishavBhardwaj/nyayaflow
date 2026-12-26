// TEST COPY ONLY. Presses "Try again" on cases whose last answers the app refused. Used by the evaluation.
if (process.env.NYAYA_TEST_COPY !== 'yes') throw new Error('retry.mjs only runs inside the test copy');
const jar = {}, base = process.env.APP_URL + '/api';
const call = async (path, body) => {
  const res = await fetch(base + path, { method: body ? 'POST' : 'GET', body: body, headers: { cookie: Object.entries(jar).map(([k, v]) => `${k}=${v}`).join('; '), 'X-XSRF-TOKEN': jar['XSRF-TOKEN'] ?? '' } });
  for (const c of res.headers.getSetCookie()) { const [k, v] = c.split(';')[0].split('='); jar[k] = v; }
  return `${res.status} ${res.ok ? '' : await res.text()}`;
};
await call('/csrf'); await call('/login', new URLSearchParams({ username: 'clerk', password: process.env.DEMO_PASSWORD })); await call('/csrf');
for (const ref of process.argv.slice(2)) console.log(ref, await call(`/cases/${ref}/arguments/retry`, new URLSearchParams()));
