// Downloads any file that is missing and refuses one whose fingerprint has changed.
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { sources } from './sources.mjs';
const extra = [{ key: 'ni-hi', url: 'https://indiacode.gov.in/server/api/core/bitstreams/54478714-cfdd-4e30-bdd5-6c5d473868ac/content', sha256: '648b9f17f1ea28ba317e0da6415f1ef496b61af91f7cd451af8425d6dddd0e00' }];
await Promise.all([...sources, ...extra].map(async s => {
  const file = `files/${s.key}.pdf`;
  if (!existsSync(file)) {
    const res = await fetch(s.url, { headers: { 'user-agent': 'Mozilla/5.0' } });
    if (!res.ok) throw new Error(`${s.key}: ${res.status} ${s.url}`);
    writeFileSync(file, Buffer.from(await res.arrayBuffer()));
  }
  const got = createHash('sha256').update(readFileSync(file)).digest('hex');
  if (got !== s.sha256) throw new Error(`${s.key}: the file has changed since it was read (${got})`);
}));
console.log(sources.length, 'files present and unchanged');
