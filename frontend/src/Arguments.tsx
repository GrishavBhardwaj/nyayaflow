import { useCallback, useEffect, useState } from 'react';
import { api, post, type ArgClaim, type ArgumentsView, type Argument, type CaseCite, type Side } from './api';
import { longDate, show, sideName, stageName, standing } from './logic';
import { Notice } from './main';
import { Source } from './Papers';

const message = (e: unknown) => e instanceof Error ? e.message : 'Something went wrong';
const sides: Side[] = ['COMPLAINANT', 'ACCUSED'];

function Cite({ c }: { c: CaseCite }) {
  const name = c.kind ? <Source passage={c.passageId} doc={c.documentId} field={c.kind === 'FACT' ? c.targetId : null} quote={c.quote}>{c.label}</Source> : null;
  if (!c.ok) return <li className="badtext"><b>Blocked.</b> {name && <>{name}: </>}{c.problem}</li>;
  return <li>{name}: {c.kind === 'LAW' ? <q>{c.quote}</q> : c.dataType ? show(c.dataType, c.quote) : c.quote}{c.supportNote && <span className="badtext"> Does not support the point: {c.supportNote}</span>}</li>;
}

/** A judge or lawyer may overrule the source checker on one point, with a reason. */
function Settle({ id, settle }: { id: string; settle: (id: string, reason: string) => Promise<void> }) {
  const [open, setOpen] = useState(false), [reason, setReason] = useState(''), [error, setError] = useState('');
  if (!open) return <button className="small" onClick={() => setOpen(true)}>The sources do support this</button>;
  return <form onSubmit={async e => { e.preventDefault(); try { await settle(id, reason); } catch (x) { setError(message(x)); } }}><label>Why they do<textarea rows={2} value={reason} onChange={e => setReason(e.target.value)} /></label>{error && <Notice>{error}</Notice>}
    <div className="actions"><button className="primary" disabled={!reason.trim()}>Unblock this point</button><button type="button" onClick={() => setOpen(false)}>Cancel</button></div></form>;
}

export function Claims({ list, citations, names, side, answers, settle }: { list: ArgClaim[]; citations: CaseCite[]; names: Record<string, string>; side?: Side; answers?: string; settle?: (id: string, reason: string) => Promise<void> }) {
  return <ol className="claims">{list.map(c => { const cites = citations.filter(k => k.claimId === c.id), s = standing(c, cites), bad = s.state === 'blocked';
    return <li key={c.id} className={bad ? 'blocked' : ''}><p><span className="mark-no">{c.label}</span> {c.text}</p>
      {(c.defence || c.answers) && <p className="sub">{c.defence && <>{side === 'ACCUSED' ? 'Raises the defence' : 'Meets the defence'}: "{names[c.defence]}". </>}{c.answers && <>{answers ? `Answers ${answers}` : 'Draws on'} {c.answers}.</>}</p>}
      <details open={bad}><summary>{bad ? 'Blocked: see why' : `${s.state === 'waiting' ? 'Sources, not checked yet' : s.state === 'settled' ? 'Sources, settled by a person' : 'Sources checked'} (${cites.length})`}</summary>
        {c.wholeNote && <p className="badtext">{c.wholeNote}</p>}{c.settledBy && <p className="sub">{c.settledBy}: {c.settledReason}</p>}<ul className="cites">{cites.map(k => <Cite key={k.id} c={k} />)}</ul>{s.canSettle && settle && <Settle id={c.id} settle={settle} />}</details></li>; })}</ol>;
}

function Team({ side, args, view, settle }: { side: Side; args: Argument[]; view: ArgumentsView; settle?: (id: string, reason: string) => Promise<void> }) {
  const final = args.find(a => a.side === side && !a.rebuttal), rebuttal = args.find(a => a.side === side && a.rebuttal), of = (a: Argument) => view.claims.filter(c => c.argumentId === a.id), them = sides.find(s => s !== side)!;
  return <section className="team"><h3>{sideName[side]}</h3>
    {!final ? <p className="sub">Not argued yet.</p> : <>{final.stance === 'CONCEDES' && <p><b>Conceded.</b></p>}<p>{final.text}</p><Claims list={of(final)} citations={view.citations} names={view.defenceNames} side={side} settle={settle} />
      {final.gaps.length > 0 && <div className="gaps"><b>Cannot be shown on this record</b><ul>{final.gaps.map((g, i) => <li key={i}>{g}</li>)}</ul></div>}</>}
    {rebuttal && <><h4>Rebuttal</h4><Claims list={of(rebuttal)} citations={view.citations} names={view.defenceNames} side={side} settle={settle} answers={`the ${sideName[them].toLowerCase()}'s`} /></>}</section>;
}

function Progress({ view }: { view: ArgumentsView }) {
  const cell = (stage: string, side: Side | null) => { const s = view.stages.find(x => x.stage === stage && x.side === side); return !s ? <span className="sub">Waiting for the step before</span> : s.status === 'IMPORTED' ? <span className="good">Done</span> : s.status === 'REJECTED' ? <span className="badtext">Refused: {s.error}</span> : s.status === 'CANCELLED' ? <span className="sub">Withdrawn</span> : <span className="look">Ready for Claude Code</span>; };
  return <div className="scroll"><table><thead><tr><th>Step</th><th>Complainant's team</th><th>Accused's team</th></tr></thead><tbody>
    <tr><td>{stageName.FRAME}</td><td colSpan={2}>{cell('FRAME', null)}</td></tr>
    {(['RESEARCH', 'DRAFT', 'LEAD', 'REBUTTAL', 'SUPPORT'] as const).map(s => <tr key={s}><td>{stageName[s]}</td>{sides.map(x => <td key={x}>{cell(s, x)}</td>)}</tr>)}
    {(['ANALYSIS', 'ANALYSIS_CHECK', 'CRITIC'] as const).map(s => <tr key={s}><td>{stageName[s]}</td><td colSpan={2}>{cell(s, null)}</td></tr>)}</tbody></table></div>;
}

export function Arguments({ reference, canRun, role, open, round, tick, changed }: { reference: string; canRun: boolean; role: string; open: boolean; round?: number; tick: number; changed: () => void }) {
  const [view, setView] = useState<ArgumentsView>(), [error, setError] = useState(''), [busy, setBusy] = useState(false), path = `/cases/${encodeURIComponent(reference)}/arguments`;
  const load = useCallback(() => api<ArgumentsView>(round ? `${path}?round=${round}` : path).then(setView, e => setError(message(e))), [path, round]);
  useEffect(() => { load(); }, [load, tick]);
  const waiting = view?.stages.filter(s => s.status === 'PREPARED').length ?? 0, refused = view?.stages.some(s => s.status === 'REJECTED') ?? false;
  const act = async (p: string) => { setBusy(true); setError(''); try { await post(p, {}); await load(); changed(); } catch (e) { setError(message(e)); } finally { setBusy(false); } };
  if (!view) return error ? <Notice>{error}</Notice> : <p>Loading…</p>;
  const states = view.claims.map(c => standing(c, view.citations.filter(k => k.claimId === c.id)).state), blocked = states.filter(s => s === 'blocked').length, unchecked = states.filter(s => s === 'waiting').length, analysed = view.stages.some(s => s.stage === 'CRITIC' && s.status === 'IMPORTED');
  const settle = analysed && open && !view.stale && (role === 'JUDGE' || role === 'LAWYER') ? async (id: string, reason: string) => { await post(`/cases/${encodeURIComponent(reference)}/claims/${id}/support`, { reason }); await load(); changed(); } : undefined;
  return <><div className="head"><h2>Arguments</h2>
    <div className="actions">{canRun && open && refused && !view.stale && <button className="primary" disabled={busy} onClick={() => act(path + '/retry')}>Prepare refused steps again</button>}{canRun && open && view.canStart && <button className="primary" disabled={busy} onClick={() => act(path)}>{view.version ? 'Start a new round' : 'Prepare arguments'}</button>}</div></div>
    {error && <Notice>{error}</Notice>}
    {view.version > 0 && view.stale && !round && <Notice tone="warn">A fact, rule or holiday has changed since these arguments were prepared. They no longer match the record.</Notice>}
    {!view.canStart && view.cannotStart && (view.version === 0 || view.stale) && <Notice tone="warn">{view.cannotStart}</Notice>}
    {view.version === 0 && <p>Nothing prepared yet. One agent frames the issues. Then each side gets its own team, and one rebuttal. After that the sources are checked, and a neutral analyst and a critic go through it all.</p>}
    {waiting > 0 && !view.stale && <div className="panel run"><b>{waiting} {waiting === 1 ? 'step is' : 'steps are'} waiting for Claude Code</b><p>In Claude Code, opened on this project folder, type:</p><code>/run-case {reference}</code><p className="sub">It carries on through all the steps, 14 jobs in all, and uses your own Claude plan. This page updates by itself.</p></div>}
    {view.version > 0 && !analysed && <Progress view={view} />}
    {view.issues.length > 0 && <Notice tone="warn">Each side argues its own case. These are not findings. {unchecked > 0 ? 'Code has checked that sources exist and are quoted exactly. Whether they support each point is still to be checked.' : 'Code checked that sources exist and are quoted exactly. A separate agent checked that they support each point.'}{blocked > 0 && ` ${blocked} ${blocked === 1 ? 'point' : 'points'} failed and ${blocked === 1 ? 'is' : 'are'} blocked.`}</Notice>}
    {view.issues.map(i => <section key={i.id} className="panel issue"><h2>{i.issueNo}. {i.question}</h2><p className="sub">{i.why}</p>{view.arguments.length > 0 && <div className="teams">{sides.map(s => <Team key={s} side={s} args={view.arguments.filter(a => a.issueId === i.id)} view={view} settle={settle} />)}</div>}</section>)}
    {view.defences.length > 0 && <section className="panel"><h2>The seven common defences</h2><div className="scroll"><table><thead><tr><th>Defence</th><th>Accused's team</th><th>Complainant's answer</th></tr></thead><tbody>{Object.entries(view.defenceNames).map(([key, name]) => { const a = view.defences.find(d => d.key === key && d.side === 'ACCUSED'), c = view.defences.find(d => d.key === key && d.side === 'COMPLAINANT');
      return <tr key={key}><td>{name}</td><td>{a && <><b>{a.status === 'ARGUED' ? 'Argued' : 'Not supported on this record'}.</b> {a.reason}</>}</td><td>{c ? <><b>{c.status === 'ANSWERED' ? 'Answered' : 'Not answered'}.</b> {c.reason}</> : a?.status === 'ARGUED' ? <span className="sub">Rebuttal to come</span> : ''}</td></tr>; })}</tbody></table></div></section>}
    {view.chronology.length > 0 && <section className="panel"><details><summary><h2 className="inline">Dates in order</h2></summary><div className="scroll"><table><tbody>{view.chronology.map((e, i) => <tr key={i}><td className="nowrap">{longDate(e.date)}</td><td><Source doc={e.documentId} field={e.fieldId}>{e.what}</Source></td></tr>)}</tbody></table></div><p className="sub">From confirmed facts only. Where two papers give different dates, both are listed.</p></details></section>}
    {view.version > 0 && <section className="panel"><details><summary><h2 className="inline">How the teams were kept apart</h2></summary><p>Each step is done by a new agent that can open only its own folder. The app refuses an answer without a record of what was opened, and the database refuses to give one side the other's work before the rebuttal.</p>
      <div className="scroll"><table><thead><tr><th>Step</th><th>Was given work from</th><th>Files opened</th><th>Agent</th></tr></thead><tbody>{view.stages.map((s, i) => <tr key={i}><td>{s.side ? `${sideName[s.side]}: ` : ''}{stageName[s.stage]}</td><td>{s.usedWorkOf.map(u => { const [a, b] = u.split(' '); return b ? `${sideName[a as Side]}: ${stageName[b as keyof typeof stageName]}` : stageName[a as keyof typeof stageName]; }).join(', ') || 'Nobody'}</td><td className="detail">{s.filesOpened.join(', ')}</td><td className="detail">{s.agentRef ? `${s.agentRef.slice(0, 10)}, ${s.model}` : ''}</td></tr>)}</tbody></table></div></details></section>}
    {view.version > 0 && <p className="sub">Round {view.version}, started by {view.startedBy}, {view.startedAt!.slice(0, 16)} UTC.</p>}</>;
}
