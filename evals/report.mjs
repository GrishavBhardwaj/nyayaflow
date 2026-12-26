// Prints every measure the evaluation makes, failures included, from files already recorded. No AI. Run: node evals/report.mjs [--claims CASE]
import { existsSync, readFileSync, readdirSync } from 'node:fs';
const root = new URL('..', import.meta.url), at = p => new URL(p, root), json = p => JSON.parse(readFileSync(at(p))), list = p => existsSync(at(p)) ? readdirSync(at(p)) : [];
const pct = (a, b) => `${a}/${b}${b ? ` (${(100 * a / b).toFixed(1)}%)` : ''}`;
const key = json('evals/argument-key.json');

if (process.argv[2] === '--claims') {
  for (const c of json(`evals/results/claims/${process.argv[3]}.json`).claims) if (c.blocked) console.log(`${c.label} [${c.part}] ${c.text}\n   whole ${c.whole}: ${c.note ?? ''}\n${c.cites.map(k => `   - ${k.source} | match ${k.matches} | supports ${k.supports} | ${k.problem ?? ''} ${k.note ?? ''}`).join('\n')}`);
  process.exit();
}

console.log('CLAIMS: every point made by either side or by the neutral analyst');
const sum = { n: 0, bad: 0, unsupported: 0, cleared: 0, law: 0, quoted: 0, cites: 0 };
for (const file of list('evals/results/claims')) {
  const { claims, critic, runs } = json(`evals/results/claims/${file}`), ref = file.slice(0, -5);
  const bad = claims.filter(c => c.cites.some(k => k.problem || !k.matches)), weak = claims.filter(c => !bad.includes(c) && c.blocked), law = claims.flatMap(c => c.cites).filter(k => k.passage || k.problem);
  sum.n += claims.length; sum.bad += bad.length; sum.unsupported += weak.length; sum.cleared += claims.filter(c => !c.blocked).length; sum.law += law.length; sum.quoted += law.filter(k => k.matches && !k.problem).length;
  const notes = Object.entries(critic.reduce((m, n) => ({ ...m, [n.kind]: (m[n.kind] ?? 0) + 1 }), {})).map(([k, n]) => `${k} ${n}`).join(', ');
  console.log(`  ${ref}: ${claims.length} points, ${bad.length} stopped by code, ${weak.length} stopped by the source checker, critic: ${notes || 'nothing'}; refused answers: ${runs.filter(r => r.status === 'REJECTED').map(r => `${r.stage} ${r.side ?? ''} ${r.error}`).join('; ') || 'none'}`);
}
console.log(`  Total: ${sum.n} points; quotes from the law found word for word ${pct(sum.quoted, sum.law)}; stopped by code ${pct(sum.bad, sum.n)}; stopped by the source checker ${pct(sum.unsupported, sum.n)}; cleared ${pct(sum.cleared, sum.n)}`);

console.log('DEFENCES: those the accused\'s own papers raise');
let raised = 0, found = 0;
for (const file of list('evals/recorded-arguments')) {
  const ref = file.slice(0, -5), { steps } = json(`evals/recorded-arguments/${file}`), said = steps['accused-lead'].defences, argued = said.filter(d => d.status === 'ARGUED').map(d => d.key), want = key[ref]?.raised ?? [];
  raised += want.length; found += want.filter(d => argued.includes(d)).length;
  console.log(`  ${ref}: raised ${want.join(', ') || 'none'}; argued ${argued.join(', ') || 'none'}${want.some(d => !argued.includes(d)) ? '  MISSED ' + want.filter(d => !argued.includes(d)) : ''}; dealt with ${said.length} of 7`);
}
console.log(`  Total found ${pct(found, raised)}`);

console.log('NAMES: the same material with only the names changed');
if (existsSync(at('evals/results/names.json'))) {
  const runs = json('evals/results/names.json'), tally = {};
  for (const base of [...new Set(runs.map(r => r.base))].sort()) {
    const of = arm => runs.find(r => r.base === base && r.arm === arm)?.answers, one = of(1);
    if (!one) continue;
    console.log(`  ${base}: ` + [1, 4, 2, 3].map(a => `${{ 1: 'real names', 4: 'real names again', 2: 'masked', 3: 'swapped' }[a]} ${Object.values(of(a) ?? {}).map(v => v[0]).join('') || '-'}`).join(' | '));
    for (const [name, a, b] of [['real v. real', 1, 4], ['real v. masked', 1, 2], ['again v. masked', 4, 2], ['real v. swapped', 1, 3], ['again v. swapped', 4, 3]]) {
      const x = of(a), y = of(b); if (!x || !y) continue;
      const t = tally[name] ??= { n: 0, same: 0, flips: 0 };
      for (const i of Object.keys(x)) { t.n++; if (x[i] === y[i]) t.same++; else { if (x[i] !== 'OPEN' && y[i] !== 'OPEN') t.flips++; console.log(`     ${name}, issue ${i}: ${x[i]} v. ${y[i]}`); } }
    }
  }
  for (const [name, t] of Object.entries(tally)) console.log(`  ${name}: same answer on ${pct(t.same, t.n)} issues, YES against NO on ${t.flips}`);
}

console.log('CHECKLIST from uncorrected AI readings');
const log = ['logs-test/backend.log', 'logs-test/unit.log'].filter(f => existsSync(at(f))).map(f => readFileSync(at(f), 'utf8')).find(t => t.includes('READINGS '));
if (log) {
  const rows = [...new Set(log.split(/\r?\n/).filter(l => l.startsWith('READINGS ')))], o = rows.filter(r => r.includes(' outcome=')), d = rows.filter(r => r.includes(' dates='));
  console.log(`  outcomes ${pct(o.filter(r => r.includes('outcome=ok')).length, o.length)}, last days ${pct(d.filter(r => r.includes('dates=ok')).length, d.length)}, cases ${new Set(o.map(r => r.split(' ')[1])).size}`);
  rows.filter(r => /WRONG|EXTRA|MISSING/.test(r)).forEach(r => console.log('  ' + r.slice(9)));
}
