import { useCallback, useEffect, useState } from 'react';
import { api, post, type CheckResult, type ChecksView, type CheckStep, type Outcome, type Rule } from './api';
import { longDate, outcomeText, readings, show } from './logic';
import { Source } from './Library';
import { Cover } from './Shell';
import { Notice } from './main';

const message = (e: unknown) => e instanceof Error ? e.message : 'Something went wrong';
const Badge = ({ value }: { value: Outcome }) => <span className={`outcome ${value}`}>{outcomeText[value]}</span>;

function Steps({ steps, title }: { steps: CheckStep[]; title: string }) {
  return <section className="reading"><h3>{title} <Badge value={steps[0].readingOutcome} /></h3>
    <ol>{steps.map(s => <li key={s.stepNo}><span>{s.description}{s.documentId && <> <a href={`#/documents/${s.documentId}`}>See paper</a></>}</span>{s.resultDate && <time dateTime={s.resultDate}>{longDate(s.resultDate)}</time>}</li>)}</ol></section>;
}

function Check({ result, view }: { result: CheckResult; view: ChecksView }) {
  const ways = readings(view.steps, result.id), used = new Set(ways.flat().map(s => s.ruleId));
  return <li><details className="check-row"><summary><Badge value={result.outcome} /><span className="grow"><b>{result.title}{result.chequeNo && <span className="cheque"> Cheque {result.chequeNo}</span>}</b><small>{result.summary}</small></span></summary>
    <div className="inside">{ways.map((w, i) => <Steps key={i} steps={w} title={w[0].readingLabel || (ways.length > 1 ? `Count ${i + 1}` : 'Steps')} />)}
      {view.rules.some(r => used.has(r.id)) && <section><h3>Law used</h3>{view.rules.filter(r => used.has(r.id)).map(r => <Source key={r.id} rule={r} />)}</section>}</div></details></li>;
}

/** Old or new law, worked out from the filing date, and what follows from that. */
function Applies({ view }: { view: ChecksView }) {
  const items = view.run!.applicable, rule = (id: string | null) => view.rules.find(r => r.id === id);
  if (!items.length) return null;
  return <section className="panel"><h2>Which law applies</h2>{items.map(i => <details key={i.key} className="law"><summary>{i.title}: <b>{i.answer}</b></summary>
    <ol className="why">{i.steps.map((s, n) => <li key={n}>{s.text}{s.date && <> <time dateTime={s.date}>{longDate(s.date)}</time></>}</li>)}</ol>{[...new Set(i.steps.map(s => s.rule))].map(rule).filter((r): r is Rule => !!r).map(r => <Source key={r.id} rule={r} />)}</details>)}</section>;
}

export function Checks({ reference, canRun }: { reference: string; canRun: boolean }) {
  const [view, setView] = useState<ChecksView>(), [error, setError] = useState(''), [busy, setBusy] = useState(false), path = `/cases/${encodeURIComponent(reference)}/checks`;
  const load = useCallback(() => api<ChecksView>(path).then(setView, e => setError(message(e))), [path]);
  useEffect(() => { load(); }, [load]);
  async function run() { setBusy(true); setError(''); try { await post(path, {}); await load(); } catch (e) { setError(message(e)); } finally { setBusy(false); } }
  if (!view) return <main>{error ? <Notice>{error}</Notice> : <p>Loading…</p>}</main>;
  const { run: last, results } = view, count = (o: Outcome) => results.filter(r => r.outcome === o).length, unverified = view.rules.some(r => r.status === 'unverified'), disputed = view.rules.filter(r => r.status === 'disputed');
  return <main><a className="back" href="#/">All cases</a><Cover reference={reference} title={view.file.title} court={view.file.courtName} at="checks" /><div className="head"><h2>Checklist</h2>{canRun && <button className={!last || view.stale ? 'primary' : ''} disabled={busy} onClick={run}>{last ? 'Run again' : 'Run checks'}</button>}</div>
    <p className="label">AI-assisted draft. Not a judgment.</p>{error && <Notice>{error}</Notice>}
    {view.unconfirmed > 0 && <Notice tone="warn">{view.unconfirmed} {view.unconfirmed === 1 ? 'paper is' : 'papers are'} still to be confirmed. Only confirmed facts are checked.</Notice>}
    {!last ? <p>No checks yet. They use confirmed facts and dated rules. No AI is involved.</p> : <>
      {view.stale && <Notice tone="warn">A fact, rule or holiday has changed since this was run. Run the checks again.</Notice>}
      {unverified && <Notice tone="warn">The law and court holidays used here are unverified. A lawyer has not checked them yet.</Notice>}
      {disputed.length > 0 && <Notice>A lawyer has reported a problem with a rule used here: {disputed.map(r => r.title).join('; ')}.</Notice>}
      <p className="tally"><span><b>{count('FAIL')}</b> not met</span><span><b>{count('UNCLEAR')}</b> need a person</span><span><b>{count('PASS')}</b> met</span></p>
      <ul className="rows checks">{results.map(r => <Check key={r.id} result={r} view={view} />)}</ul>
      <Applies view={view} />
      <section className="panel"><h2>Cost of settling, by stage</h2>{last.settlement.length ? <><div className="scroll"><table><thead><tr><th>When it is paid</th><th className="num">Extra</th><th className="num">Total to pay</th></tr></thead>
        <tbody>{last.settlement.map(s => <tr key={s.when}><td>{s.when}</td><td className="num">{s.percent === 0 ? 'None' : `${show('AMOUNT', String(s.extra))} (${s.percent}%)`}</td><td className="num">{show('AMOUNT', String(s.total))}</td></tr>)}</tbody></table></div>
        <p className="sub">Worked out on the full cheque amount. Settling needs the complainant's agreement and the court's.</p>{view.rules.filter(r => r.ruleKey === 'settlement_costs' || r.ruleKey === 'settlement_consent').map(r => <Source key={r.id} rule={r} />)}</> : <p>The cheque amount is missing, or the papers give different amounts.</p>}</section>
      <p className="sub">Run {last.version}, by {last.runBy}, {last.runAt.slice(0, 16)} UTC.</p></>}</main>;
}

