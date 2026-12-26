import { useCallback, useEffect, useState } from 'react';
import { api, post, type AnalysisView, type Answer, type Outcome2 } from './api';
import { Claims } from './Arguments';
import { answerText, noteText, outcomes } from './logic';
import { Notice } from './main';

const message = (e: unknown) => e instanceof Error ? e.message : 'Something went wrong';
const answers: Answer[] = ['YES', 'NO', 'OPEN'];

/** One finding at a time. There is deliberately no way to record several together. */
function Finding({ view, issueId, path, reload }: { view: AnalysisView; issueId: string; path: string; reload: () => Promise<void> }) {
  const all = view.findings.filter(f => f.issueId === issueId), now = all[0], proposed = view.analysis.find(a => a.issueId === issueId)!, home = proposed.id;
  const reasons = view.claims.filter(c => c.homeId === home && c.part === 'VIEW' && !c.blocked).map(c => c.text).join(' ');
  const [open, setOpen] = useState(false), [response, setResponse] = useState<'AGREE' | 'DISAGREE' | 'EDIT' | ''>(''), [answer, setAnswer] = useState<Answer | ''>(''), [text, setText] = useState(''), [reason, setReason] = useState(''), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  const pick = (r: 'AGREE' | 'DISAGREE' | 'EDIT') => { setResponse(r); setText(r === 'EDIT' ? now?.finding ?? reasons : ''); setAnswer(r === 'EDIT' ? now?.answer ?? proposed.answer ?? '' : ''); };
  const save = async () => {
    setBusy(true); setError('');
    try { await post(`${path}/findings`, { issueId, response, answer: answer || null, finding: text, reason, afterVersion: now?.version ?? 0 }); setOpen(false); setResponse(''); setReason(''); await reload(); }
    catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  const name = `r-${issueId}`;
  return <div className="finding"><h3>Judge's finding</h3>
    {now ? <><p><b>{answerText[now.answer]}.</b> {now.finding}</p><p className="sub">Reason: {now.reason}</p><p className="sub">{now.judge}, version {now.version}, {now.recordedAt.slice(0, 16)} UTC</p></> : <p className="sub">To be recorded by the judge.</p>}
    {view.canJudge && !view.stale && !open && <button onClick={() => setOpen(true)}>{now ? 'Change finding' : 'Record finding'}</button>}
    {open && <form onSubmit={e => { e.preventDefault(); save(); }}>
      <fieldset><legend>The proposed view</legend>{([['AGREE', 'I agree'], ['DISAGREE', 'I disagree'], ['EDIT', now ? 'Write or edit it myself' : 'Edit it']] as const).map(([k, t]) => <label key={k}><input type="radio" name={name} checked={response === k} disabled={k === 'AGREE' && !reasons} onChange={() => pick(k)} /> {t}</label>)}</fieldset>
      {!reasons && <p className="sub">There is no checked reason to agree with, so write your own finding.</p>}
      {response && response !== 'AGREE' && <><fieldset><legend>Your answer to the question</legend>{answers.map(a => <label key={a}><input type="radio" name={name + 'a'} checked={answer === a} onChange={() => setAnswer(a)} /> {answerText[a]}</label>)}</fieldset>
        <label>Your finding<textarea rows={4} value={text} onChange={e => setText(e.target.value)} /></label></>}
      {response && <label>Your reason<textarea rows={3} value={reason} onChange={e => setReason(e.target.value)} /></label>}
      {error && <Notice>{error}</Notice>}
      <div className="actions"><button className="primary" disabled={busy || !response || !reason.trim()}>Save this finding</button><button type="button" onClick={() => setOpen(false)}>Cancel</button></div></form>}
    {all.length > 1 && <details><summary>Earlier versions ({all.length - 1})</summary>{all.slice(1).map(f => <p key={f.id} className="sub">Version {f.version}: {answerText[f.answer]}. {f.finding} Reason: {f.reason}</p>)}</details>}</div>;
}

function Decide({ view, path, reload }: { view: AnalysisView; path: string; reload: () => Promise<void> }) {
  const [outcome, setOutcome] = useState<Outcome2 | ''>(''), [reason, setReason] = useState(''), [error, setError] = useState(''), [busy, setBusy] = useState(false), d = view.decision;
  const missing = view.issues.filter(i => !view.findings.some(f => f.issueId === i.id)).length;
  const save = async () => { setBusy(true); setError(''); try { await post(`${path}/decision`, { outcome, reason, afterVersion: d?.version ?? 0 }); setReason(''); setOutcome(''); await reload(); } catch (e) { setError(message(e)); } finally { setBusy(false); } };
  return <section className="panel"><h2>What the case comes to</h2>
    {d && <><p><b>{outcomes[d.outcome]}.</b> {d.reason}</p><p className="sub">{d.judge}, version {d.version}</p></>}
    {d && !d.stands && <Notice tone="warn">A finding has changed since this was decided, so it no longer counts. Decide again.</Notice>}
    {missing > 0 ? <p>The judge decides this after recording a finding on every issue. {missing} {missing === 1 ? 'is' : 'are'} still open.</p>
      : view.canJudge && !view.stale && <form onSubmit={e => { e.preventDefault(); save(); }}>
        <fieldset><legend>{d ? 'Decide again' : 'Decide'}</legend>{(Object.keys(outcomes) as Outcome2[]).map(o => <label key={o}><input type="radio" name="outcome" checked={outcome === o} onChange={() => setOutcome(o)} /> {outcomes[o]}</label>)}</fieldset>
        {(outcome === 'CONVICT' || outcome === 'ACQUIT') && <p className="sub">This needs evidence taken and both sides heard (section 278 BNSS, section 255 CrPC). Nothing in this app shows that has happened.</p>}
        <label>Your reason<textarea rows={3} value={reason} onChange={e => setReason(e.target.value)} /></label>{error && <Notice>{error}</Notice>}
        <button className="primary" disabled={busy || !outcome || !reason.trim()}>Save and prepare the draft order</button></form>}</section>;
}

export function Analysis({ reference, role, open, round, tick, changed }: { reference: string; role: string; open: boolean; round?: number; tick: number; changed: () => void }) {
  const [view, setView] = useState<AnalysisView>(), [error, setError] = useState(''), path = `/cases/${encodeURIComponent(reference)}`;
  const load = useCallback(() => api<AnalysisView>(`${path}/analysis${round ? `?round=${round}` : ''}`).then(v => setView({ ...v, canJudge: role === 'JUDGE' && open }), e => setError(message(e))), [path, role, open, round]), reload = async () => { await load(); changed(); };
  useEffect(() => { load(); }, [load, tick]);
  if (!view) return error ? <Notice>{error}</Notice> : <p>Loading…</p>;
  const settle = open && !view.stale && (role === 'JUDGE' || role === 'LAWYER') ? async (id: string, reason: string) => { await post(`${path}/claims/${id}/support`, { reason }); await reload(); } : undefined;
  const loose = view.notes.filter(n => n.issueNo === null), bad = view.checks.filter(c => !c.ok).length;
  return <><h2 className="hide">Issues and findings</h2>
    {view.version === 0 && <p>Nothing here yet. Start from <a href={`#/cases/${reference}/arguments`}>Arguments</a>.</p>}
    {view.version > 0 && view.stale && !round && <Notice tone="warn">A fact, rule or holiday has changed since this was prepared. Start a new round of arguments.</Notice>}
    {view.version > 0 && !view.ready && <p>The analysis is not finished. <a href={`#/cases/${reference}/arguments`}>See which step is next</a>.</p>}
    {view.ready && <Notice tone="warn">The AI proposes. The judge decides each issue, one at a time, and gives a reason. The critic raised {view.notes.length === 0 ? 'nothing' : `${view.notes.length} ${view.notes.length === 1 ? 'point' : 'points'}`}{bad > 0 && ` and is not satisfied on ${bad} ${bad === 1 ? 'item' : 'items'}`}.</Notice>}
    {view.ready && view.issues.map(i => { const a = view.analysis.find(x => x.issueId === i.id)!, of = (part: string) => view.claims.filter(c => c.homeId === a.id && c.part === part), notes = view.notes.filter(n => n.issueNo === i.issueNo), check = view.checks.find(c => c.kind === 'ISSUE' && c.key === `${i.issueNo}`), reasons = of('VIEW');
      const list = (part: string) => of(part).length ? <Claims list={of(part)} citations={view.citations} names={view.defenceNames} settle={settle} /> : <p className="sub">Nothing on this record.</p>;
      return <section key={i.id} className="panel issue"><h2>{i.issueNo}. {i.question}</h2>
        <div className="teams"><div className="team"><h3>For the complainant</h3>{list('FOR_COMPLAINANT')}</div><div className="team"><h3>For the accused</h3>{list('FOR_ACCUSED')}</div></div>
        <h3>The law</h3>{list('LAW')}
        {a.openQuestions.length > 0 && <><h3>Open questions</h3><ul>{a.openQuestions.map((q, n) => <li key={n}>{q}</li>)}</ul></>}
        <div className="proposed"><h3>Proposed view</h3>{a.answer === null ? <p>This court shows it only after the judge has recorded a finding.</p> : reasons.every(c => c.blocked) ? <><p>None. No reason given for one passed its source check.</p>{list('VIEW')}</> : <><p><b>{answerText[a.answer]}.</b></p>{list('VIEW')}</>}</div>
        {(notes.length > 0 || check && !check.ok) && <div className="critic"><h3>What the critic says</h3><ul>{check && !check.ok && <li>{check.reason}</li>}{notes.map(n => <li key={n.id}><b>{noteText[n.kind]}{n.claim ? ` (${n.claim})` : n.defence && `: ${view.defenceNames[n.defence]}`}.</b> {n.text}</li>)}</ul></div>}
        <Finding view={view} issueId={i.id} path={path} reload={reload} /></section>; })}
    {view.ready && <Decide view={view} path={path} reload={reload} />}
    {view.orderStep?.startsWith('REFUSED') && <Notice>The last draft was refused. {view.orderStep.replace('REFUSED: ', '')}. <a href={`#/cases/${reference}/arguments`}>Prepare it again</a></Notice>}
    {view.orderStep === 'DONE' && <p><a className="button" href={`#/cases/${reference}/draft`}>Open the draft order</a></p>}
    {view.ready && <section className="panel"><details open={view.checks.some(c => c.kind === 'DEFENCE' && !c.ok) || loose.length > 0}><summary><h2 className="inline">What the critic checked</h2></summary>
      {loose.length > 0 && <ul>{loose.map(n => <li key={n.id}><b>{noteText[n.kind]}{n.defence && `: ${view.defenceNames[n.defence]}`}.</b> {n.text}</li>)}</ul>}
      <div className="scroll"><table><tbody>{view.checks.map(c => <tr key={c.kind + c.key}><td>{c.kind === 'ISSUE' ? `Issue ${c.key}` : view.defenceNames[c.key]}</td><td className={c.ok ? 'good' : 'badtext'}>{c.ok ? 'Satisfied' : 'Not satisfied'}</td><td>{c.reason}</td></tr>)}</tbody></table></div></details></section>}</>;
}
