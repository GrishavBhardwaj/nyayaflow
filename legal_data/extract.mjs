// Turns the downloaded Acts and judgments into passages: one per section, or one per numbered paragraph.
// Reads the output of `pdftohtml -xml`, because font sizes tell footnotes, note numbers and watermarks from the real text.
// Usage: node extract.mjs <xml folder> <output file> [--report]
import { readFileSync, writeFileSync } from 'node:fs';
import { sources } from './sources.mjs';
const [xmlDir, outFile, report] = process.argv.slice(2);
const decode = s => s.replace(/<[^>]+>/g, '').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(+n)).replace(/&amp;/g, '&').replace(/\u00ad/g, '-').replace(/[\u0000-\u0008\u000b-\u001f\ue000-\uf8ff\ufffd]/g, '');
const old = { '005': '…', '021': '‘', '022': '’', '023': '“', '024': '”', '026': '–' }; // how older court files wrote curly quotes
const tidy = s => s.replace(/\\(005|02[12346])/g, (_, c) => old[c]).replace(/[ \t\u00a0]+/g, ' ').replace(/ +([,;:.)\]])/g, '$1').replace(/\[ /g, '[').trim();

function lines(key) {
  const xml = readFileSync(`${xmlDir}/${key}.xml`, 'utf8'), fonts = {}, weight = {}, pages = [];
  for (const m of xml.matchAll(/<fontspec id="(\d+)" size="(\d+)" family="([^"]*)" color="[^"]*"( opacity="[^"]*")?/g)) fonts[m[1]] = { size: +m[2], faint: !!m[4], bold: false };
  for (const p of xml.split('<page ').slice(1)) {
    const height = +p.match(/height="(\d+)"/)[1], number = +p.match(/number="(\d+)"/)[1], list = [];
    for (const m of p.matchAll(/<text top="(-?\d+)" left="(-?\d+)" width="(-?\d+)" height="(\d+)" font="(\d+)">(.*?)<\/text>/gs)) {
      const f = fonts[m[5]], t = decode(m[6]);
      if (!f || f.faint || !t.trim() || number > 1 && t.trim() === 'JUDGMENT') continue; // the last is a watermark across older judgments
      const run = { top: +m[1], left: +m[2], right: +m[2] + +m[3], h: +m[4], size: f.size, bold: /<b>/.test(m[6]), t };
      weight[f.size] = (weight[f.size] ?? 0) + t.length;
      const last = list.findLast(l => Math.abs(l.top + l.h / 2 - run.top - run.h / 2) < Math.max(l.h, run.h) * .55);
      if (last && list.indexOf(last) >= list.length - 3) { last.runs.push(run); if (run.h > last.h) { last.h = run.h; last.top = run.top; } }
      else list.push({ top: run.top, h: run.h, runs: [run] });
    }
    pages.push({ number, height, list: list.sort((a, b) => a.top - b.top) });
  }
  const body = +Object.entries(weight).sort((a, b) => b[1] - a[1])[0][0];
  return { pages, body };
}

const plain = l => tidy(l.runs.map(r => r.t).join(' '));
function clean({ pages, body }, statute, marginLetters) {
  const seen = {};
  const edge = (p, l) => l.top < p.height * .1 || l.top > p.height * .9, shape = l => plain(l).toLowerCase().replace(/[\d\s]+/g, '');
  for (const p of pages) for (const s of new Set(p.list.filter(l => edge(p, l)).map(shape))) seen[s] = (seen[s] ?? 0) + 1;
  const out = [];
  for (const p of pages) {
    let list = p.list.filter(l => {
      l.runs.sort((a, b) => a.left - b.left);
      const text = plain(l);
      return !/^[-–—\s]*(page\s*)?\d{1,3}[-–—\s]*$/i.test(text) && !(edge(p, l) && seen[shape(l)] > Math.max(2, pages.length * .3)) && !/^(www\.)?(taxguru\.in|livelaw\.in)$/i.test(text) && !/^http:\/\/JUDIS|^SUPREME COURT OF INDIA Page \d/.test(text);
    });
    // Footnotes: from the first small line that starts with a note number, when everything below it is small too.
    const small = l => Math.max(...l.runs.filter(r => r.t.trim().length > 1 || l.runs.length === 1).map(r => r.size), 0) <= body * .92;
    for (let i = list.length - 1, from = -1; i >= 0; i--) {
      if (!small(list[i])) break;
      const t = plain(list[i]), first = list[i].runs[0];
      if (statute ? /^(\d{1,2}|\*)\s?\.? ?[A-Z\[“"*]/.test(t) : /^\d{1,3}$/.test(first.t.trim()) || /^\d{1,3} [A-Z(\[“"]/.test(t)) from = i;
      if (from >= 0 && (i === 0 || !small(list[i - 1]))) { list = list.slice(0, from); break; }
      if (i === 0 && from >= 0) list = list.slice(0, from);
    }
    for (const l of list) {
      const runs = l.runs.filter(r => !(r.size <= body * .75 && /^\s*[\d*†#]+\s*$/.test(r.t)) && !(statute && r.size <= body * .75 && r.t.trim().length < 3));
      if (!runs.length) continue;
      let text = '';
      for (const [i, r] of runs.entries()) text += (i && r.left - runs[i - 1].right > body * .16 && !text.endsWith(' ') ? ' ' : '') + r.t;
      text = tidy(text);
      if (marginLetters) text = text.replace(/^[A-H] (?=\d+\.)/, '');
      if (text) out.push({ page: p.number, top: l.top, left: runs[0].left, bold: runs[0].bold || (runs[1]?.bold && /^[\s\[(\d]*$/.test(runs[0].t)), text });
    }
  }
  const gaps = {};
  out.forEach((l, i) => { if (i && out[i - 1].page === l.page) { const g = l.top - out[i - 1].top; gaps[g] = (gaps[g] ?? 0) + 1; } });
  const usual = +(Object.entries(gaps).sort((a, b) => b[1] - a[1])[0]?.[0] ?? 20);
  out.forEach((l, i) => { l.fresh = i > 0 && out[i - 1].page === l.page && l.top - out[i - 1].top > usual * 1.18; });
  return out;
}
const join = ls => ls.map((l, i) => (i ? (l.fresh || /^(\([a-z0-9]{1,4}\)|Provided|Explanation|Illustration|Exception)/i.test(l.text) ? '\n' : ' ') : '') + l.text).join('').replace(/([a-z])- ([a-z])/g, '$1-$2').trim();

function sections(ls, s) {
  const start = /^\[?\s*(\d{1,3}(?: ?[A-Z]{1,2})?)\s?\.\s*(\S.*)/, heads = [];
  const body = /enacted/.test(s.begins.source) ? ls.findIndex(l => s.begins.test(l.text)) : ls.findLastIndex(l => s.begins.test(l.text));
  if (body < 0) throw new Error(`${s.key}: the start of the Act was not found`);
  let last = 0;
  for (let i = body; i < ls.length; i++) {
    if (s.ends?.test(ls[i].text)) { ls = ls.slice(0, i); break; }
    const m = ls[i].text.match(start), n = m && parseInt(m[1]);
    if (m && n >= last && n <= last + (ls[i].bold ? 30 : 1) && (ls[i].bold || /[.—–]\s?[—–-]/.test(ls.slice(i, i + 4).map(l => l.text).join(' '))) && !heads.some(h => h.no === m[1].replace(' ', ''))) { heads.push({ i, no: m[1].replace(' ', '') }); last = n; }
  }
  const out = heads.map((h, k) => {
    let part = ls.slice(h.i, heads[k + 1]?.i);
    const cut = part.findIndex((l, i) => i > 0 && /^\[?\s*(CHAPTER [IVXL]+[A-Z]*\b|PART [IVX]+\b|THE SCHEDULE|SCHEDULE|[A-Z]\.[—–-]+\s?[A-Z][a-z])/.test(l.text) && !/^SCHEDULE\b.*[a-z]{4}/.test(l.text));
    const rest = cut > 0 ? part.slice(cut) : [];
    if (cut > 0) part = part.slice(0, cut);
    const text = join(part), heading = tidy(text.replace(/^\[?\s*\d+\s?[A-Z]*\s?\.\s*/, '').split(/[.\s]*[—–]|\.\s?-/)[0]).replace(/^\[|[.\]]$/g, '').slice(0, 200);
    return { locator: `Section ${h.no}`, heading, text, page: ls[h.i].page, rest };
  });
  const tail = out.at(-1)?.rest ?? [];
  if (s.schedule && tail.length) out.push({ locator: 'The Schedule', heading: s.schedule, text: join(tail), page: tail[0].page });
  return out.map(({ rest, ...p }) => p);
}

/** One passage per numbered paragraph, and per sub-paragraph such as 5.3. Quoted paragraphs from other judgments are indented or out of sequence, so they stay inside the paragraph that quotes them. */
function paragraphs(ls, s) {
  const nums = ls.map((l, i) => { const m = l.text.match(/^(\d{1,3})(?:\.(\d{1,2}))?\s?[.)]?\s?(?=\D|$)/); return m && (m[2] ? /^\d+\.\d+\.?\s*[A-Z“"‘(\[]/.test(l.text) : /^\d+\s?[.)]/.test(l.text)) ? { i, n: +m[1], sub: +(m[2] ?? 0), left: l.left } : null; }).filter(Boolean);
  const whole = nums.filter(x => !x.sub), from = s.after ? ls.findIndex(l => s.after.test(l.text)) : 0;
  const pairs = whole.filter(x => x.n === 2 && x.i >= from), base = pairs.find(x => whole.some(y => y.n === 3 && y.i > x.i && Math.abs(y.left - x.left) < (s.margin ?? 20))) ?? pairs[0];
  if (!base) return [...new Set(ls.map(l => l.page))].map(p => ({ locator: `Page ${p}`, heading: null, text: join(ls.filter(l => l.page === p)), page: p }));
  const near = x => Math.abs(x.left - base.left) < (s.margin ?? 45), first = whole.findLast(x => x.n === 1 && near(x) && x.i < base.i) ?? base, heads = [{ ...first, opinion: 1 }];
  for (const x of nums) {
    const prev = heads.at(-1);
    if (x.i <= prev.i || !(near(x) || x.sub && Math.abs(x.left - base.left) < 70)) continue;
    if (x.sub) { if (x.n === prev.n && x.sub === prev.sub + 1) heads.push({ ...x, opinion: prev.opinion }); }
    else if (x.n === prev.n + 1 || x.n > prev.n + 1 && x.n <= prev.n + 3 && !whole.some(y => y.i > prev.i && near(y) && y.n > prev.n && y.n < x.n)) heads.push({ ...x, opinion: prev.opinion });
    else if (x.n === 1 && prev.n > 8 && !whole.some(y => y.i > x.i && near(y) && y.n === prev.n + 1) && whole.some(y => y.i > x.i && near(y) && y.n === 2)) heads.push({ ...x, opinion: prev.opinion + 1 });
  }
  const out = heads.map((h, k) => ({ locator: `Para ${h.n}${h.sub ? '.' + h.sub : ''}${h.opinion > 1 ? ` (opinion ${h.opinion})` : ''}`, heading: null, i: h.i, end: heads[k + 1]?.i ?? ls.length, page: ls[h.i].page }));
  // A passage of several pages is too long to check by eye, so it is split at the page breaks.
  return [{ locator: 'Opening', heading: null, i: 0, end: first.i, page: 1 }, ...out].flatMap(({ i, end, ...p }) => {
    const part = ls.slice(i, end), pages = [...new Set(part.map(l => l.page))];
    if (join(part).length < 6000 || pages.length < 2) return [{ ...p, text: join(part) }];
    return pages.map((n, k) => ({ ...p, locator: p.locator + (k ? `, page ${n}` : ''), text: join(part.filter(l => l.page === n)), page: n }));
  }).filter(p => p.text);
}

/** Search works on pieces of about 1,000 characters, cut at line or sentence ends. The passage stays whole for reading and quoting. */
function chunks(text) {
  const out = [''];
  for (const bit of text.split(/(?<=\n)|(?<=[.;:?—][”"’']?\s)(?=[A-Z(“"\[])/)) {
    if (out.at(-1) && out.at(-1).length + bit.length > 1000) out.push('');
    for (let rest = bit; rest;) { const room = Math.max(200, 1400 - out.at(-1).length); if (rest.length <= room) { out[out.length - 1] += rest; break; } const at = rest.lastIndexOf(' ', room) + 1 || room; out[out.length - 1] += rest.slice(0, at); rest = rest.slice(at); out.push(''); }
  }
  return out.map(c => c.trim()).filter(Boolean);
}

const hindi = JSON.parse(readFileSync('work/hindi.json', 'utf8'));
const all = [];
for (const s of sources) {
  const ls = clean(lines(s.key), s.kind === 'STATUTE', !!s.margin);
  let passages = s.kind === 'STATUTE' ? sections(ls, s) : paragraphs(ls, s);
  const { begins, ends, after, margin, schedule, ...meta } = s;
  all.push({ ...meta, passages: passages.map(p => ({ ...p, chunks: chunks(p.text), ...(s.key === 'ni' && hindi[p.locator] ? { hindi: chunks(hindi[p.locator]) } : {}) })) });
  if (report) {
    const n = passages.map(p => parseInt(p.locator.match(/\d+/)?.[0] ?? 0)), gaps = [];
    for (let i = 1; i < n.length; i++) if (n[i] > n[i - 1] + 1) gaps.push(`${n[i - 1]}-${n[i]}`);
    console.log(s.key.padEnd(15), String(passages.length).padStart(4), 'passages, longest', String(Math.max(...passages.map(p => p.text.length))).padStart(6), 'last', passages.at(-1).locator, gaps.length ? 'GAPS ' + gaps.join(' ') : '');
  }
}
writeFileSync(outFile, all.map(s => JSON.stringify(s)).join('\n') + '\n');
