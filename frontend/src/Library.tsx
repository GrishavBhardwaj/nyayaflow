import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { api, post, type Citation, type CitationReport, type Hit, type Hits, type Law, type Passage, type Review, type Rule } from './api';
import { longDate, reviewText, show, tally } from './logic';
import { Notice } from './main';

const message = (e: unknown) => e instanceof Error ? e.message : 'Something went wrong';
export const Status = ({ value }: { value: Rule['status'] }) => <span className={`tagged ${value}`}>{reviewText[value]}</span>;
const life = (x: { kind: string; inForceFrom: string; inForceTo: string | null }) => x.kind === 'JUDGMENT' ? `Decided ${show('DATE', x.inForceFrom)}` : x.inForceTo ? `Repealed. Still governs cases pending before ${show('DATE', '2024-07-01')}` : 'In force';

/** One rule with the words it rests on. Also used on the checklist. */
export function Source({ rule, children }: { rule: Rule; children?: ReactNode }) {
  return <details className="law"><summary>{rule.title} <Status value={rule.status} /></summary>
    <blockquote>{rule.text}</blockquote>{rule.value.rows && <div className="scroll"><table><thead><tr><th>Subject</th><th>Old Code (CrPC)</th><th>New Code (BNSS)</th></tr></thead><tbody>{rule.value.rows.map(r => <tr key={r[1]}><td>{r[0]}</td><td>{r[1]}</td><td>{r[2]}</td></tr>)}</tbody></table></div>}<p>{rule.passageId ? <a href={`#/law/passage/${rule.passageId}`}>{rule.sourceTitle}, {rule.locator}</a> : <><a href={rule.url} target="_blank" rel="noreferrer">{rule.sourceTitle}</a>, {rule.locator}</>}. {rule.citation}.</p>
    <p className="sub">In force from {show('DATE', rule.effectiveFrom)}{rule.effectiveTo && ` to ${show('DATE', rule.effectiveTo)}`}. Version {rule.version}. Read on {show('DATE', rule.retrievedOn)}.</p>{rule.note && <p className="sub">{rule.note}</p>}{children}</details>;
}

const tabs = [['search', 'Search'], ['citations', 'Check citations'], ['rules', 'Rules'], ['holidays', 'Holidays'], ['sources', 'Sources']] as const;
const Tabs = ({ now }: { now: string }) => <nav className="tabs" aria-label="Law library">{tabs.map(([key, label]) => <a key={key} href={`#/law/${key}`} aria-current={now === key ? 'page' : undefined}>{label}</a>)}</nav>;

export function LawPages({ page, id, lawyer }: { page: string; id?: string; lawyer: boolean }) {
  if (page === 'passage' && id) return <PassagePage id={id} />;
  return <main><h1>Law library</h1><Tabs now={page} />{page === 'search' ? <Search first={id ?? ''} /> : page === 'citations' ? <CheckCitations /> : <Reviewed key={page} page={page} lawyer={lawyer} />}</main>;
}

function Results({ title, hits }: { title: string; hits: Hit[] }) {
  return <section><h2 className="gap">{title}</h2>{hits.length ? <ul className="rows">{hits.map(h => <li key={h.passageId}><a className="hit" href={`#/law/passage/${h.passageId}`}><span className="grow"><b>{h.sourceTitle}, {h.locator}</b><small>{h.heading ? `${h.heading.replace(/[.”"]+$/, m => m.replace(/\./g, ''))}. ` : ''}{life(h)}.</small><span className="snippet">{h.snippet}</span></span></a></li>)}</ul> : <p>Nothing found.</p>}</section>;
}

function Search({ first }: { first: string }) {
  const [hits, setHits] = useState<Hits>(), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  useEffect(() => { if (!first) return; let live = true; setBusy(true); setError(''); api<Hits>(`/law/search?q=${encodeURIComponent(first)}`).then(h => { if (live) setHits(h); }, e => { if (live) setError(message(e)); }).finally(() => { if (live) setBusy(false); }); return () => { live = false; }; }, [first]);
  function submit(e: FormEvent<HTMLFormElement>) { e.preventDefault(); const q = String(new FormData(e.currentTarget).get('q')).trim(); if (q) location.hash = `#/law/search/${encodeURIComponent(q)}`; }
  return <><form className="searchbar" role="search" onSubmit={submit}><label>Search Acts and judgments, in English or Hindi<input key={first} name="q" type="search" defaultValue={first} maxLength={500} required /></label><button className="primary" disabled={busy}>Search</button></form>
    {error && <Notice>{error}</Notice>}{!first && <p className="sub">Try "cheque given as security", "section 143A" or "नोटिस वापस". Search runs on this computer.</p>}
    <div aria-live="polite" aria-busy={busy}>{first && hits && <>{(hits.judgmentsFirst ? ['Judgments', 'Acts'] : ['Acts', 'Judgments']).map(t => <Results key={t} title={t} hits={t === 'Acts' ? hits.acts : hits.judgments} />)}<p className="sub">Closest matches first. A match is not legal advice, and no lawyer has checked these texts unless marked.</p></>}</div></>;
}

function PassagePage({ id }: { id: string }) {
  const [p, setP] = useState<Passage>(), [error, setError] = useState('');
  useEffect(() => { setP(undefined); api<Passage>(`/law/passages/${id}`).then(setP, e => setError(message(e))); }, [id]);
  if (!p) return <main>{error ? <Notice>{error}</Notice> : <p>Loading…</p>}</main>;
  return <main><a href="#/law/search">Law library</a><div className="head"><div><h1>{p.sourceTitle}, {p.locator}</h1><p className="sub">{p.citation}. {life(p)}. <Status value={p.status} /></p></div></div>
    <article className="panel passage">{p.text}</article>
    <p className="sub">Page {p.page} of the <a href={p.url} target="_blank" rel="noreferrer">file this was read from</a> on {show('DATE', p.retrievedOn)}. Footnotes are left out.</p>
    <p className="actions">{p.previous && <a className="button" href={`#/law/passage/${p.previous}`}>Previous</a>}{p.next && <a className="button" href={`#/law/passage/${p.next}`}>Next</a>}</p></main>;
}

const Verdict = ({ c }: { c: Citation }) => <li><div className="hit"><span className={`verdict ${c.blocked ? 'badtext' : 'good'}`}>{c.blocked ? 'Blocked' : 'Found'}</span><span className="grow"><b>{c.text}</b><small>{c.message}{c.passageId && <> <a href={`#/law/passage/${c.passageId}`}>Open</a></>}</small></span></div></li>;

function CheckCitations() {
  const [text, setText] = useState(''), [report, setReport] = useState<CitationReport>(), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  async function submit(e: FormEvent) { e.preventDefault(); setBusy(true); setError(''); try { setReport(await post<CitationReport>('/citations/check', { text })); } catch (x) { setError(message(x)); } finally { setBusy(false); } }
  return <><form className="stack" onSubmit={submit}><label>Paste any legal text. Each section, judgment and quotation in it is looked up.<textarea rows={6} maxLength={20000} value={text} onChange={e => { setText(e.target.value); setReport(undefined); }} required /></label><button className="primary" disabled={busy}>Check</button></form>
    {error && <Notice>{error}</Notice>}
    <div aria-live="polite">{report && (report.citations.length + report.quotes.length === 0 ? <Notice tone="warn">No citation or quotation was recognised in this text.</Notice> : <>
      {report.blocked ? <Notice>At least one citation or quotation is blocked.</Notice> : <Notice tone="good">Every source exists and every quotation matches it.</Notice>}
      <p className="sub">This does not check whether a source supports the point being made. That needs a separate check and a person.</p>
      {report.citations.length > 0 && <><h2 className="gap">Citations</h2><ul className="rows">{report.citations.map((c, i) => <Verdict key={i} c={c} />)}</ul></>}
      {report.quotes.length > 0 && <><h2 className="gap">Quotations</h2><ul className="rows">{report.quotes.map((c, i) => <Verdict key={i} c={c} />)}</ul></>}</>)}</div></>;
}

// ---- lawyer review ----

function ReviewBox({ kind, id, last, lawyer, onDone }: { kind: 'RULE' | 'HOLIDAY' | 'SOURCE'; id: string; last?: Review; lawyer: boolean; onDone: () => Promise<unknown> }) {
  const [open, setOpen] = useState(false), [note, setNote] = useState(''), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  async function send(decision: Review['decision']) { setBusy(true); setError(''); try { await post('/law/reviews', { kind, targetId: id, decision, note }); setOpen(false); setNote(''); await onDone(); } catch (e) { setError(message(e)); } finally { setBusy(false); } }
  return <div className="review">{last && <p className={last.decision === 'PROBLEM' ? 'badtext' : 'good'}>{last.decision === 'PROBLEM' ? `Problem reported by ${last.reviewer}: ${last.note}` : `Confirmed by ${last.reviewer}`}, {last.at.slice(0, 10)}.{last.decision === 'CONFIRMED' && last.note && ` ${last.note}`}</p>}
    {error && <Notice>{error}</Notice>}
    {lawyer && (open ? <><label>What is wrong?<textarea rows={2} value={note} maxLength={2000} onChange={e => setNote(e.target.value)} autoFocus /></label><div className="actions"><button className="primary" disabled={busy || !note.trim()} onClick={() => send('PROBLEM')}>Report problem</button><button onClick={() => setOpen(false)}>Cancel</button></div></>
      : <div className="actions">{last?.decision !== 'CONFIRMED' && <button disabled={busy} onClick={() => send('CONFIRMED')}>Confirm against source</button>}<button disabled={busy} onClick={() => setOpen(true)}>Report a problem</button></div>)}</div>;
}

function Reviewed({ page, lawyer }: { page: string; lawyer: boolean }) {
  const [law, setLaw] = useState<Law>(), [error, setError] = useState(''), [court, setCourt] = useState('DELHI'), [left, setLeft] = useState(false);
  const load = useCallback(() => api<Law>('/law').then(setLaw, e => setError(message(e))), []);
  useEffect(() => { load(); }, [load]);
  if (!law) return error ? <Notice>{error}</Notice> : <p>Loading…</p>;
  const last = (id: string) => law.reviews.find(r => r.targetId === id), holidays = law.holidays.filter(h => h.courtId === court);
  const all: { status: Rule['status'] }[] = page === 'rules' ? law.rules : page === 'holidays' ? holidays : law.sources, t = tally(all), keep = (x: { status: Rule['status'] }) => !left || x.status !== 'verified';
  return <><p className="tally"><span><b>{t.verified}</b> of {all.length} verified</span>{t.disputed > 0 && <span className="badtext"><b>{t.disputed}</b> with a problem</span>}</p>
    <p className="sub">{lawyer ? 'Open the source, compare the words, then confirm. One at a time.' : 'Only a lawyer can confirm these. Until then, treat them as unverified.'}</p>
    <div className="filters"><label className="check"><input type="checkbox" checked={left} onChange={e => setLeft(e.target.checked)} /> Hide verified</label>{page === 'holidays' && <label>Court<select value={court} onChange={e => setCourt(e.target.value)}><option value="DELHI">Delhi</option><option value="GURUGRAM">Gurugram</option></select></label>}</div>
    {page === 'rules' && <section className="panel">{law.rules.filter(keep).map(r => <Source key={r.id} rule={r}><ReviewBox kind="RULE" id={r.id} last={last(r.id)} lawyer={lawyer} onDone={load} /></Source>)}</section>}
    {page === 'holidays' && <><p className="sub">2026 only. Weekly holidays are under Rules. Court vacations are not included.</p><section className="panel">{holidays.filter(keep).map(h => <details key={h.id} className="law"><summary><span className="nowrap">{longDate(h.day)}</span> {h.name}{h.open && <b> (court open)</b>} <Status value={h.status} /></summary><p><a href={h.url} target="_blank" rel="noreferrer">{h.citation}</a></p><ReviewBox kind="HOLIDAY" id={h.id} last={last(h.id)} lawyer={lawyer} onDone={load} /></details>)}</section></>}
    {page === 'sources' && <><p className="sub">Confirming a source means the text loaded here matches the official copy.</p><section className="panel">{law.sources.filter(keep).map(s => <details key={s.id} className="law"><summary>{s.title} <Status value={s.status} /></summary><p>{s.citation}. {life(s)}. {s.passages} passages.</p><p className="actions"><a href={`#/law/passage/${s.first}`}>Read the loaded text</a><a href={s.url} target="_blank" rel="noreferrer">Open the original</a></p><p className="sub detail">File fingerprint {s.sha256}, read on {show('DATE', s.retrievedOn)}.</p><ReviewBox kind="SOURCE" id={s.id} last={last(s.id)} lawyer={lawyer} onDone={load} /></details>)}</section></>}</>;
}
