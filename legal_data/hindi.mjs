// The official Hindi text of the Act, for finding sections only. Its PDF letters are garbled when copied, so the pages are read
// by OCR. The section numbers are clear in the PDF, so their positions on the page say where each section starts.
// Nobody quotes this text: a Hindi match always opens the English section.
import { readFileSync, writeFileSync } from 'node:fs';
const xml = readFileSync('work/xml/ni-hi.xml', 'utf8'), starts = [];
let last = 0;
for (const p of xml.split('<page ').slice(1)) {
  const page = +p.match(/number="(\d+)"/)[1], height = +p.match(/height="(\d+)"/)[1];
  for (const m of [...p.matchAll(/<text top="(\d+)" left="(\d+)"[^>]*>(.*?)<\/text>/gs)].sort((a, b) => a[1] - b[1] || a[2] - b[2])) {
    const t = m[3].replace(/<[^>]+>/g, '').replace(/[\u200c\u200d]/g, '').trim(), n = t.match(/^\[?(\d{1,3})\s?([क-घ])?\s?\./);
    if (!n || +m[2] > 330) continue;
    const no = +n[1], letter = n[2] ? 'ABCD'['कखगघ'.indexOf(n[2])] : '';
    if (no >= last && no <= last + 12 && !starts.some(s => s.no === no + letter)) { starts.push({ no: no + letter, page, at: +m[1] / height }); last = no; }
  }
}
const lines = [];
for (let page = 1; page <= starts.at(-1).page + 2; page++) {
  let tsv; try { tsv = readFileSync(`work/hi/p-${String(page).padStart(2, '0')}.tsv`, 'utf8'); } catch { break; }
  const rows = tsv.split('\n').map(r => r.split('\t')), high = +rows.find(r => r[0] === '1')[9], by = new Map();
  for (const r of rows) if (r[0] === '5' && +r[10] > 20) { const k = r.slice(2, 5).join(); by.set(k, by.get(k) ?? { page, at: +r[7] / high, words: [] }); by.get(k).words.push(r[11]); }
  lines.push(...by.values());
}
const out = {};
starts.forEach((s, i) => {
  const next = starts[i + 1], after = (l, x) => l.page > x.page || l.page === x.page && l.at >= x.at - .006;
  out[`Section ${s.no}`] = lines.filter(l => after(l, s) && !(next && after(l, next)) && l.at < .93).map(l => l.words.join(' ')).join(' ').replace(/^\S{0,5}\.\s*/, '').slice(0, 3500);
});
writeFileSync('work/hindi.json', JSON.stringify(out, null, 1));
console.log('Hindi sections found:', starts.length);
