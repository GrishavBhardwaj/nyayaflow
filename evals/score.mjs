// Marks recorded AI answers against the answer keys. Names compare exactly apart from spacing, punctuation and case.
import { existsSync, readFileSync, readdirSync } from 'node:fs';
const root = new URL('..', import.meta.url), json = p => JSON.parse(readFileSync(new URL(p, root)));
const folder = process.argv[2] ?? 'evals/recorded'; // or evals/recorded-haiku
const norm = v => v === null ? null : /^\d+(\.0+)?$/.test(v) ? String(Number(v)) : v.normalize('NFKC').toLowerCase().replace(/[\p{P}\p{S}\s]+/gu, ' ').trim();
const free = new Set(['liability_basis', 'defence_stated', 'delay_condonation', 'delivery_status', 'complainant_bank_branch', 'deponent_capacity']); // wording may be longer or shorter
let all = 0, right = 0;
for (const ref of readdirSync(new URL(`${folder}/`, root))) {
  const c = json(`cases/${ref}/case.json`); let n = 0, ok = 0; const wrong = [];
  for (const d of c.documents) {
    const file = `${folder}/${ref}/${d.file}.json`;
    if (!existsSync(new URL(file, root))) { wrong.push(`${d.file}: no answer`); n += d.expected.length; continue; }
    const got = json(file).fields;
    for (const e of d.expected) {
      const g = got.find(x => x.key === e.key && x.item === e.item), a = norm(e.value), b = norm(g?.value ?? null);
      const same = a === b || (free.has(e.key) && a && b && (a.includes(b) || b.includes(a)));
      n++; if (same) ok++; else wrong.push(`${d.file} ${e.key}#${e.item}: expected ${e.value} | got ${g?.value ?? null}`);
    }
    for (const g of got) if (!d.expected.some(e => e.key === g.key && e.item === g.item) && g.value !== null) wrong.push(`${d.file} ${g.key}#${g.item}: extra ${g.value}`);
  }
  console.log(`${ref} (${c.language}): ${ok}/${n} fields match`); wrong.forEach(w => console.log('  ' + w)); all += n; right += ok;
}
console.log(`Total ${right}/${all}`);
