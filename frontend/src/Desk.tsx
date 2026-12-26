import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { api, post, type ActionKind, type AnalysisView, type CaseView, type ChecksView, type DeskView, type DocType, type DraftView, type Me, type RunDetail, type TraceView } from './api';
import { Analysis } from './Analysis';
import { Arguments } from './Arguments';
import { Draft } from './Draft';
import { actionText, answerText, longDate, nextStep, outcomes, sentenceText, show, sideName, stageName, stateText } from './logic';
import { Notice } from './main';
import { Pane, Papers, Source, type Target } from './Papers';

const message = (e: unknown) => e instanceof Error ? e.message : 'Something went wrong';
export type Tab = 'summary' | 'analysis' | 'draft' | 'arguments' | 'trace';
const tabs: [Tab, string][] = [['summary', 'Summary'], ['analysis', 'Issues'], ['draft', 'Draft order'], ['arguments', 'Arguments'], ['trace', 'Full trace']];

// ---- level 1: one page ----

function Summary({ desk, analysis, checks, reference }: { desk: DeskView; analysis?: AnalysisView; checks?: ChecksView; reference: string }) {
  const complaint = desk.facts.filter(f => f.docType === 'COMPLAINT'), one = (label: string) => complaint.find(f => f.label === label), cheques = [...new Set(desk.facts.filter(f => f.docType === 'CHEQUE').map(f => f.documentId))];
  const cell = (doc: string, label: string) => { const f = desk.facts.find(x => x.documentId === doc && x.label === label); return f ? <Source doc={doc} field={f.fieldId}>{show(f.dataType, f.value)}</Source> : '—'; };
  const party = (label: string) => { const f = one(label); return <><dt>{label}</dt><dd>{f ? <Source doc={f.documentId} field={f.fieldId}>{f.value}</Source> : 'Not confirmed'}</dd></>; };
  const dates = desk.chronology.filter(e => !e.what.endsWith(', complaint') || e.what.startsWith('Complaint filed')), off = checks?.results.filter(r => r.outcome !== 'PASS') ?? [], decision = analysis?.decision;
  return <><section className="panel"><h2>The case</h2><dl className="facts">{party('Complainant')}{party('Accused')}</dl>
    {cheques.length > 0 && <div className="scroll"><table><thead><tr><th>Cheque</th><th>Date</th><th>Amount</th></tr></thead><tbody>{cheques.map(c => <tr key={c}><td>{cell(c, 'Cheque number')}</td><td>{cell(c, 'Cheque date')}</td><td>{cell(c, 'Amount in figures')}</td></tr>)}</tbody></table></div>}
    {dates.length > 0 && <ol className="dates">{dates.map((e, i) => <li key={i}><time>{longDate(e.date)}</time> <Source doc={e.documentId} field={e.fieldId}>{e.what}</Source></li>)}</ol>}</section>
    {checks?.run && <section className="panel"><h2>Checks</h2><p>{checks.results.length - off.length} of {checks.results.length} are met.</p>{off.length > 0 && <ul>{off.map(r => <li key={r.id}><b>{r.title}{r.chequeNo && ` (${r.chequeNo})`}: {r.outcome === 'FAIL' ? 'not met' : 'needs a person'}.</b> {r.summary}</li>)}</ul>}<p><a href={`#/cases/${reference}/checks`}>See every step</a></p></section>}
    {analysis?.ready && <section className="panel"><h2>Issues</h2><div className="scroll"><table className="cards"><thead><tr><th>Issue</th><th>Proposed view</th><th>Judge's finding</th><th>Critic</th></tr></thead><tbody>{analysis.issues.map(i => { const a = analysis.analysis.find(x => x.issueId === i.id), f = analysis.findings.find(x => x.issueId === i.id), n = analysis.notes.filter(x => x.issueNo === i.issueNo).length;
      return <tr key={i.id}><td>{i.issueNo}. {i.question}</td><td data-label="Proposed view">{a?.answer ? answerText[a.answer] : 'Shown after the finding'}</td><td data-label="Finding">{f ? <b>{answerText[f.answer]}</b> : 'Not recorded'}</td><td data-label="Critic">{n || 'None'}</td></tr>; })}</tbody></table></div></section>}
    {decision?.stands && <section className="panel"><h2>Outcome</h2><p><b>{outcomes[decision.outcome]}.</b> {decision.reason}</p>{desk.sentence && <p>{sentenceText(desk.sentence)}</p>}</section>}
    {checks?.run && checks.run.settlement.length > 0 && <section className="panel"><h2>If the parties settle</h2><p className="sub">The offence can be settled with the complainant's agreement. The amount depends on the stage.</p><div className="scroll"><table><thead><tr><th>Stage</th><th className="num">Extra</th><th className="num">Total to pay</th></tr></thead><tbody>{checks.run.settlement.map((s, i) => <tr key={i}><td>{s.when}</td><td className="num">{s.percent}%</td><td className="num">{show('AMOUNT', `${s.total}`)}</td></tr>)}</tbody></table></div></section>}</>;
}

// ---- level 3: everything the agents and people did ----

function Run({ reference, id }: { reference: string; id: string }) {
  const [d, setD] = useState<RunDetail>(), [error, setError] = useState('');
  useEffect(() => { api<RunDetail>(`/cases/${encodeURIComponent(reference)}/trace/${id}`).then(setD, e => setError(message(e))); }, [reference, id]);
  if (!d) return <p>{error || 'Loading…'}</p>;
  return <><h4>What it was told</h4><pre tabIndex={0}>{d.prompt}</pre><h4>What it answered</h4>{d.withheld ? <p>This court shows it only after the judge has recorded every finding.</p> : d.output ? <pre tabIndex={0}>{JSON.stringify(d.output, null, 2)}</pre> : <p>No answer was kept.</p>}</>;
}

function Trace({ reference, tick }: { reference: string; tick: number }) {
  const [t, setT] = useState<TraceView>(), [open, setOpen] = useState<string[]>([]), [error, setError] = useState('');
  useEffect(() => { api<TraceView>(`/cases/${encodeURIComponent(reference)}/trace`).then(setT, e => setError(message(e))); }, [reference, tick]);
  if (!t) return error ? <Notice>{error}</Notice> : <p>Loading…</p>;
  const name = (s: string) => { const [a, b] = s.split(' '); return b ? `${sideName[a as keyof typeof sideName]}: ${stageName[b as keyof typeof stageName]}` : stageName[a as keyof typeof stageName]; }, state = { PREPARED: 'Waiting', IMPORTED: 'Accepted by the app', REJECTED: 'Refused', CANCELLED: 'Withdrawn' };
  return <><section className="panel"><h2>People</h2><ol className="log">{t.people.map((p, i) => <li key={i}><time>{p.at.slice(0, 16)}</time><span><b>{p.what}</b>, {p.who}{p.detail && <><br />{p.detail}</>}</span></li>)}</ol></section>
    <section className="panel"><h2>Agents</h2><p className="sub">{t.runs.length} runs. Every one is kept, also those the app refused. The model named is the one asked for: Claude Code can't prove which one answered.</p>
      <ol className="log runs">{t.runs.map(r => <li key={r.id}><time>{r.createdAt.slice(0, 16)}</time><details onToggle={e => { if (e.currentTarget.open && !open.includes(r.id)) setOpen([...open, r.id]); }}><summary><b>{r.stage === 'EXTRACT' ? `Read ${r.documentName}` : `${r.side ? `${sideName[r.side]}: ` : ''}${stageName[r.stage]}`}</b>{r.round && ` (round ${r.round})`} <span className={r.status === 'REJECTED' ? 'badtext' : r.status === 'IMPORTED' ? 'good' : 'sub'}>{state[r.status]}</span></summary>
        <dl className="facts">{([['Why refused', r.error], ['Model asked for', r.model], ['Agent', r.agentRef], ['Was given work from', r.used?.split(',').map(name).join(', ')], ['Files given', r.given], ['Files opened', r.opened], ['Finished', r.finishedAt?.slice(0, 19)], ['Started by', r.startedBy], ['Instructions', r.promptSha256], ['Input', r.inputSha256], ['Answer', r.outputSha256]] as const).map(([k, v]) => v && <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}</dl>
        {open.includes(r.id) && <Run reference={reference} id={r.id} />}</details></li>)}</ol></section></>;
}

// ---- what the judge does with the case ----

function Actions({ desk, draft, analysis, ready, done, path }: { desk: DeskView; draft?: DraftView; analysis?: AnalysisView; ready: boolean; done: () => void; path: string }) {
  const [kind, setKind] = useState<ActionKind | null>(null), [text, setText] = useState(''), [read, setRead] = useState(false), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  const pick = (k: ActionKind) => { setKind(k === kind ? null : k); setText(''); setRead(false); setError(''); };
  const kinds: ActionKind[] = desk.state === 'OPEN' ? ['ACCEPT', 'FRESH_EVALUATION', 'HUMAN_HEARING', 'MORE_EVIDENCE'] : ['REOPEN'], questions = kind === 'MORE_EVIDENCE' || kind === 'HUMAN_HEARING' ? [...new Set(analysis?.analysis.flatMap(a => a.openQuestions) ?? [])].filter(q => !text.includes(q)) : [];
  const save = async () => { setBusy(true); setError(''); try { await post(`${path}/actions`, { action: kind, text, draftVersion: kind === 'ACCEPT' ? draft?.version : null, afterVersion: desk.actions[0]?.version ?? 0 }); setKind(null); done(); } catch (e) { setError(message(e)); } finally { setBusy(false); } };
  return <section className="panel acts" aria-label="Case actions"><div className="actions">{kinds.map(k => <button key={k} aria-pressed={kind === k} disabled={k === 'ACCEPT' && !ready || k === 'FRESH_EVALUATION' && (desk.cannotRestart !== null || desk.rounds.length === 0)} onClick={() => pick(k)}>{actionText[k].button}</button>)}</div>
    {!ready && desk.state === 'OPEN' && <p className="sub">A draft can be accepted once every finding, the outcome{analysis?.decision?.outcome === 'CONVICT' && ', the sentence'} and the draft order are complete.</p>}
    {kind && <form onSubmit={e => { e.preventDefault(); save(); }}><p>{actionText[kind].explain}</p>
      {kind === 'ACCEPT' && draft?.order && <p><b>Version {draft.version}: {draft.order.sentence}</b>{draft.order.passed && ` ${sentenceText(draft.order.passed)}`} {(analysis?.notes.length ?? 0) > 0 && `The critic raised ${analysis!.notes.length} points on this case.`}</p>}
      <label>{actionText[kind].ask}<textarea rows={4} value={text} maxLength={3000} onChange={e => setText(e.target.value)} /></label>
      {questions.length > 0 && <details><summary>Add an open question from the analysis</summary><ul className="add">{questions.map(q => <li key={q}><button type="button" onClick={() => setText(text ? `${text.trimEnd()}\n${q}` : q)}>Add</button> {q}</li>)}</ul></details>}
      {kind === 'ACCEPT' && <label className="check"><input type="checkbox" checked={read} onChange={e => setRead(e.target.checked)} /> I have read version {draft?.version} in full</label>}
      {error && <Notice>{error}</Notice>}<div className="actions"><button className="primary" disabled={busy || (kind === 'ACCEPT' ? !read : !text.trim())}>{actionText[kind].confirm}</button><button type="button" onClick={() => setKind(null)}>Cancel</button></div></form>}</section>;
}

export function Desk({ reference, tab, me }: { reference: string; tab: Tab; me: Me }) {
  const [desk, setDesk] = useState<DeskView>(), [analysis, setAnalysis] = useState<AnalysisView>(), [checks, setChecks] = useState<ChecksView>(), [draft, setDraft] = useState<DraftView>(), [docs, setDocs] = useState<CaseView['documents']>([]), [types, setTypes] = useState<Record<string, string>>({});
  const [target, setTarget] = useState<Target | null>(null), [round, setRound] = useState<number>(), [tick, setTick] = useState(0), [error, setError] = useState(''), path = `/cases/${encodeURIComponent(reference)}`, judge = me.role === 'JUDGE';
  const changed = useCallback(() => setTick(t => t + 1), []);
  useEffect(() => { let on = true; Promise.all([api<DeskView>(`${path}/desk`), api<AnalysisView>(`${path}/analysis`), api<ChecksView>(`${path}/checks`), api<DraftView>(`${path}/drafts`)]).then(([d, a, c, w]) => { if (on) { setDesk(d); setAnalysis(a); setChecks(c); setDraft(w); } }, e => setError(message(e))); return () => { on = false; }; }, [path, tick]);
  useEffect(() => { api<CaseView>(path).then(v => setDocs(v.documents.filter(d => d.pageCount > 0)), () => {}); api<DocType[]>('/document-types').then(t => setTypes(Object.fromEntries(t.map(x => [x.key, x.label]))), () => {}); }, [path]);
  const waiting = (desk?.waiting ?? 0) > 0;
  useEffect(() => { if (!waiting) return; const t = setInterval(changed, 4000); return () => clearInterval(t); }, [waiting, changed]);
  if (!desk) return <main>{error ? <Notice>{error}</Notice> : <p>Loading…</p>}</main>;
  const next = nextStep(desk, analysis, draft), open = desk.state === 'OPEN', last = desk.actions.find(a => a.action !== 'FRESH_EVALUATION'), shown = round ?? desk.rounds[0]?.version, old = desk.rounds.length > 0 && shown !== desk.rounds[0].version, asked = desk.rounds.find(r => r.version === shown)?.askedFor;
  const body: Record<Tab, () => ReactNode> = {
    summary: () => <Summary desk={desk} analysis={analysis} checks={checks} reference={reference} />,
    analysis: () => <Analysis key={shown} reference={reference} role={me.role} open={open && !old} round={old ? shown : undefined} tick={tick} changed={changed} />,
    draft: () => <Draft reference={reference} canJudge={judge && open} sentence={desk.sentence} tick={tick} changed={changed} />,
    arguments: () => <Arguments key={shown} reference={reference} canRun={me.role === 'CLERK' || judge} role={me.role} open={open && !old} round={old ? shown : undefined} tick={tick} changed={changed} />,
    trace: () => <Trace reference={reference} tick={tick} />,
  };
  return <Pane.Provider value={setTarget}><main className="wide desk"><a href={`#/cases/${reference}`}>Back to {reference}</a>
    <div className="head"><div><h1>{desk.file.title}</h1><p className="sub">{reference} · {desk.file.courtName}</p></div><p className={`state ${desk.state}`}>{stateText[desk.state]}</p></div>
    <p className="label">AI-assisted draft. Not a judgment.</p>
    <div className={`next ${desk.state}`} role="status"><b>{next.text}</b> {next.tab && next.tab !== tab && <a href={`#/cases/${reference}/${next.tab}`}>{next.link}</a>}{!open && last?.instructions && <p>{last.instructions}</p>}{next.run && <p>In Claude Code, opened on this project folder, type: <code>/run-case {reference}</code></p>}</div>
    {judge && <Actions desk={desk} draft={draft} analysis={analysis} ready={next.ready} done={changed} path={path} />}
    <nav className="tabs" aria-label="Level of detail">{tabs.map(([k, name]) => <a key={k} href={`#/cases/${reference}/${k}`} aria-current={k === tab ? 'page' : undefined}>{name}</a>)}</nav>
    <div className="deskgrid"><div className="left">
      {desk.rounds.length > 1 && (tab === 'analysis' || tab === 'arguments') && <label className="pick">Round <select value={shown} onChange={e => setRound(Number(e.target.value))}>{desk.rounds.map((r, i) => <option key={r.version} value={r.version}>{r.version}{i === 0 ? ', newest' : ''}{r.askedFor ? `: ${r.askedFor.slice(0, 60)}` : ''}</option>)}</select></label>}
      {asked && (tab === 'analysis' || tab === 'arguments') && <div className="notice"><b>The judge asked for this evaluation to look at:</b><br />{asked}</div>}
      {old && (tab === 'analysis' || tab === 'arguments') && <Notice tone="warn">This is an older round, kept as it was. It can only be read.</Notice>}
      {body[tab]()}</div>
      <Papers docs={docs} types={types} target={target} onPick={setTarget} onClose={() => setTarget(null)} /></div></main></Pane.Provider>;
}
