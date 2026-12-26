import { useCallback, useEffect, useLayoutEffect, useState } from 'react';
import { api, post, type DraftPoint, type DraftView, type Sentence } from './api';
import { answerText, outcomes, sentenceText, show, sideName } from './logic';
import { Notice } from './main';
import { Source } from './Papers';

function Points({ list, none = 'Nothing that passed its source check.' }: { list: DraftPoint[]; none?: string }) {
  if (!list.length) return <p className="sub">{none}</p>;
  return <>{list.map((p, i) => <div key={i} className="para"><p>{p.text}</p><details><summary>Sources ({p.sources.length})</summary><ul className="cites">{p.sources.map((s, n) => <li key={n}><Source passage={s.passage_id} doc={s.document_id} field={s.field_id} quote={s.quote}>{s.label}</Source>{s.quote && <>: <q>{s.quote}</q></>}</li>)}</ul></details></div>)}</>;
}
const Waiting = () => <p className="blank">To be recorded by the judge.</p>;

type Start = { months: number; fine: number; compensation: number };

/** The judge's own sentence. An option only fills in the boxes; nothing is chosen until it is saved with a reason. */
function Pass({ start, version, path, done }: { start?: Start; version: number; path: string; done: () => void }) {
  const [f, setF] = useState({ months: '', fine: '', compensation: '', terms: '', reason: '' }), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  useLayoutEffect(() => { if (start) setF(x => ({ ...x, months: `${start.months}`, fine: `${start.fine}`, compensation: `${start.compensation}` })); }, [start]);
  const save = async () => { setBusy(true); setError(''); try { await post(`${path}/sentence`, { months: Number(f.months || 0), fine: Number(f.fine || 0), compensation: Number(f.compensation || 0), terms: f.terms, reason: f.reason, afterVersion: version }); done(); } catch (e) { setError(e instanceof Error ? e.message : 'Could not save'); } finally { setBusy(false); } };
  const box = (k: 'months' | 'fine' | 'compensation', label: string) => <label>{label}<input type="number" min={0} step={k === 'months' ? 1 : 'any'} inputMode="decimal" value={f[k]} onChange={e => { const v = e.target.value; setF(x => ({ ...x, [k]: v })); }} /></label>;
  return <form className="pass" onSubmit={e => { e.preventDefault(); save(); }}><div className="grid">{box('months', 'Jail, in months')}{box('fine', 'Fine, in rupees')}{box('compensation', 'Compensation, in rupees')}</div>
    <label>Other terms (optional)<textarea rows={2} value={f.terms} onChange={e => { const v = e.target.value; setF(x => ({ ...x, terms: v })); }} /></label><label>Your reason<textarea rows={3} value={f.reason} onChange={e => { const v = e.target.value; setF(x => ({ ...x, reason: v })); }} /></label>
    {error && <Notice>{error}</Notice>}<div className="actions"><button className="primary" disabled={busy || !f.reason.trim()}>{version ? 'Replace the sentence' : 'Record the sentence'}</button></div></form>;
}

export function Draft({ reference, canJudge, sentence, tick, changed }: { reference: string; canJudge: boolean; sentence: (Sentence & { version: number }) | null; tick: number; changed: () => void }) {
  const [start, setStart] = useState<Start>();
  const [draft, setDraft] = useState<DraftView>(), [error, setError] = useState(''), path = `/cases/${encodeURIComponent(reference)}/drafts`;
  const load = useCallback((v?: number) => api<DraftView>(v ? `${path}/${v}` : path).then(setDraft, e => setError(e instanceof Error ? e.message : 'Something went wrong')), [path]);
  useEffect(() => { load(); }, [load, tick]);
  if (!draft) return error ? <Notice>{error}</Notice> : <p>Loading…</p>;
  const b = draft.body, o = draft.order, q = (no: number) => b!.issues.find(i => i.no === no)!.question, money = (n: number) => show('AMOUNT', `${n}`);
  const useOption = (x: Start) => { setStart({ ...x }); document.getElementById('sentence')?.scrollIntoView({ block: 'center' }); };
  return <><div className="head"><h2>Draft order</h2>
    {draft.versions.length > 0 && <label className="pick">Version <select value={draft.version} onChange={e => load(Number(e.target.value))}>{draft.versions.map(v => <option key={v.version} value={v.version}>{v.version}: {v.madeBecause}</option>)}</select></label>}</div>
    {!b ? <p>There is no draft yet. It is made when the analysis is finished.</p> : <>
      {!draft.current && <Notice tone="warn">This version is out of date. A fact, finding or decision has changed since, or there is a newer version.</Notice>}
      <article className="order"><header><p>{b.court}</p><h2>{b.title}</h2><p className="sub">{b.reference}</p></header>
        <h2>1. Facts</h2>{o ? <Points list={o.facts} /> : <p>As the papers state them. A paper shows what it says, not that it is true.</p>}
        <details open={!o}><summary>Confirmed details from the papers</summary><div className="scroll"><table><tbody>{b.facts.map((f, i) => <tr key={i}><td>{f.paper}</td><td><Source doc={f.document_id} field={f.field_id}>{f.detail}</Source></td><td>{show(f.data_type, f.value)}</td></tr>)}</tbody></table></div></details>
        <details><summary>Date and rule checks</summary><div className="scroll"><table><tbody>{b.checks.map((c, i) => <tr key={i}><td>{c.title}{c.cheque && ` (${c.cheque})`}</td><td>{c.summary}</td></tr>)}</tbody></table></div></details>
        <h2>2. Issues</h2><ol>{b.issues.map(i => <li key={i.no}>{i.question}</li>)}</ol>
        <h2>3. Arguments</h2>{b.arguments.map(a => <details key={a.issue_no}><summary>Issue {a.issue_no}: {q(a.issue_no)}</summary><div className="teams">{(['COMPLAINANT', 'ACCUSED'] as const).map(s => { const t = a[s === 'ACCUSED' ? 'accused' : 'complainant']; return <div key={s} className="team"><h3>{sideName[s]}</h3>{t.conceded && <p><b>Conceded.</b></p>}<Points list={t.points} /></div>; })}</div></details>)}
        <h2>4. Analysis</h2>{b.analysis.map(a => <details key={a.issue_no}><summary>Issue {a.issue_no}: {q(a.issue_no)}</summary><div className="teams"><div className="team"><h3>For the complainant</h3><Points list={a.for_complainant} /></div><div className="team"><h3>For the accused</h3><Points list={a.for_accused} /></div></div><h3>The law</h3><Points list={a.law} />{a.open_questions.length > 0 && <><h3>Open questions</h3><ul>{a.open_questions.map((x, i) => <li key={i}>{x}</li>)}</ul></>}</details>)}
        <h2>5. Findings</h2>{b.issues.map(i => { const f = draft.findings?.find(x => x.issue_no === i.no), r = o?.reasons.find(x => x.issue_no === i.no); return <section key={i.no}><h3>Issue {i.no}. {i.question}</h3>{f ? <><p><b>{answerText[f.answer]}.</b> {f.finding}</p><p className="sub">The judge's reason: {f.reason}</p></> : <Waiting />}{r && <Points list={r.points} />}</section>; })}
        <h2>6. Order</h2>{o ? <><p><b>{o.sentence}</b></p><p className="sub">The judge's reason: {o.judge_reason}</p><Points list={o.directions} none="No directions passed their source check." /></> : <Waiting />}
        {o?.outcome === 'CONVICT' && <><h2>7. Sentence and compensation: options</h2><p>For the judge to choose from, change or reject. {o.limits && <>{o.limits.most_months ? `The longest jail term is ${o.limits.most_months} months.` : 'No jail term is offered.'}{o.limits.largest_fine !== undefined && <> The largest fine is {money(o.limits.largest_fine)}.</>}</>}</p>{o.limits?.notes.map((n, i) => <p key={i} className="sub">{n}</p>)}
          {o.options.map((x, i) => <section key={i} className="option"><h3>{x.option.title}</h3><p>Jail: {x.option.months ? `${x.option.months} months` : 'none'}. Fine: {x.option.fine ? money(x.option.fine) : 'none'}. Compensation: {x.option.compensation ? money(x.option.compensation) : 'none'}{x.option.fine > 0 && x.option.compensation > 0 && ', out of the fine'}.</p>{canJudge && draft.current && <button className="small" onClick={() => useOption(x.option)}>Copy into the sentence</button>}<div className="teams"><div className="team"><h4>For</h4><Points list={x.for} /></div><div className="team"><h4>Against</h4><Points list={x.against} /></div></div></section>)}<h3 id="sentence">Sentence</h3>{o.passed ? <><p><b>{sentenceText(o.passed)}</b></p><p className="sub">The judge's reason: {o.passed.reason}</p></> : <Waiting />}{canJudge && draft.current && <Pass key={sentence?.version ?? 0} start={start} version={sentence?.version ?? 0} path={`/cases/${encodeURIComponent(reference)}`} done={() => { setStart(undefined); changed(); }} />}</>}
      </article>
      {b.left_out + (o?.left_out ?? 0) > 0 && <p className="sub">{b.left_out + (o?.left_out ?? 0)} points are left out because a source was missing, misquoted or did not support them. <a href={`#/cases/${reference}/analysis`}>See them in the analysis</a> or the <a href={`#/cases/${reference}/arguments`}>arguments</a>.</p>}
      {o && <p className="sub">{outcomes[o.outcome]} was the judge's own decision. The AI wrote the reasons around it.</p>}</>}</>;
}
