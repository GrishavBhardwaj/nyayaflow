import { useCallback, useEffect, useRef, useState, type PointerEvent } from 'react';
import { api, post, type Box, type Decision, type DocView, type Field } from './api';
import { cautions, dragBox, latest, show } from './logic';

type Place = { page: number; box: Box };
const PER_CHEQUE = new Set(['cheque_number', 'cheque_date', 'cheque_amount', 'drawee_bank', 'return_memo_date', 'return_reason']);

export function Confirm({ id, canDecide }: { id: string; canDecide: boolean }) {
  const [view, setView] = useState<DocView>(), [error, setError] = useState(''), [active, setActive] = useState<string>(), [page, setPage] = useState(1);
  const [marks, setMarks] = useState<Record<string, Place>>({}), [marking, setMarking] = useState(false), [drag, setDrag] = useState<{ from: [number, number]; to: [number, number] }>();
  const sheet = useRef<HTMLDivElement>(null);
  const load = useCallback(() => api<DocView>(`/documents/${id}`).then(v => { setView(v); return v; }), [id]);
  useEffect(() => { load().then(v => { const first = v.fields.find(f => !latest(v.decisions, f.id)) ?? v.fields[0]; if (first) { setActive(first.id); setPage(first.pageNo ?? 1); } }, e => setError(e.message)); }, [load]);
  const placeOf = (f: Field): Place | undefined => {
    if (marks[f.id]) return marks[f.id];
    const d = view && latest(view.decisions, f.id);
    if (d?.box && d.pageNo) return { page: d.pageNo, box: d.box };
    return f.box && f.pageNo ? { page: f.pageNo, box: f.box } : undefined;
  };
  const field = view?.fields.find(f => f.id === active), place = field && placeOf(field);
  useEffect(() => { if (place) sheet.current?.querySelector('.mark')?.scrollIntoView({ block: 'nearest', inline: 'nearest' }); }, [active, page]);
  if (!view) return <main>{error ? <p className="notice bad" role="alert">{error}</p> : <p>Loading…</p>}</main>;

  function choose(f: Field) { setActive(f.id); setMarking(false); const p = placeOf(f); if (p) setPage(p.page); }
  async function decide(f: Field, decision: Decision['decision'], value: string | null) {
    setError('');
    const p = placeOf(f);
    try {
      await post(`/fields/${f.id}/decisions`, { decision, value, page: decision === 'NOT_PRESENT' ? null : p?.page, box: decision === 'NOT_PRESENT' ? null : p?.box, afterVersion: latest(view!.decisions, f.id)?.version ?? 0 });
      const v = await load(), at = v.fields.findIndex(x => x.id === f.id), next = [...v.fields.slice(at + 1), ...v.fields.slice(0, at)].find(x => !latest(v.decisions, x.id));
      setMarks(m => { const { [f.id]: _, ...rest } = m; return rest; });
      if (next) { setActive(next.id); setMarking(false); if (next.pageNo) setPage(next.pageNo); }
    } catch (x) { setError(x instanceof Error ? x.message : 'Could not save'); }
  }
  const spot = (e: PointerEvent): [number, number] => { const r = sheet.current!.getBoundingClientRect(); return [(e.clientX - r.left) / r.width, (e.clientY - r.top) / r.height]; };
  function finish() { if (drag && field) { const box = dragBox(drag.from, drag.to); if (box) { setMarks(m => ({ ...m, [field.id]: { page, box } })); setMarking(false); } } setDrag(undefined); }
  const at = (b: Box) => ({ left: `${b[0] * 100}%`, top: `${b[1] * 100}%`, width: `${(b[2] - b[0]) * 100}%`, height: `${(b[3] - b[1]) * 100}%` });
  const live = drag && dragBox(drag.from, drag.to), done = view.fields.filter(f => latest(view.decisions, f.id)).length, size = view.pages.find(p => p.pageNo === page);

  return <main className="wide"><a className="back" href={`#/cases/${view.caseReference}`}>Back to {view.caseReference}</a>
    <div className="head"><div><h1>{view.typeLabel}</h1><p className="sub">{view.document.originalName}</p></div>{view.fields.length > 0 && <p className="progress" aria-live="polite">{done} of {view.fields.length} decided</p>}</div>
    {error && <p className="notice bad" role="alert">{error}</p>}
    {view.warnings && view.warnings.length > 0 && <div className="notice warn" role="status"><b>This paper contains text that tries to instruct an AI.</b> The AI is told to ignore it. Compare every value with the page.{view.warnings.map((w, i) => <blockquote key={i}>Page {w.page}: {w.quote}</blockquote>)}</div>}
    <div className="split"><section aria-label="Fields">
      {view.fields.length === 0 && <p>This paper has not been read by the AI yet.</p>}
      {view.fields.length > 0 && <p className="sub"><b>AI-assisted draft. Not a judgment.</b> Nothing counts as a fact until you decide it.</p>}
      <ol className="fields">{view.fields.map(f => <FieldCard key={f.id} f={f} many={view.fields.some(x => x.item > 1)} decision={latest(view.decisions, f.id)} active={f.id === active} place={placeOf(f)} canDecide={canDecide} marking={marking && f.id === active}
        onChoose={() => choose(f)} onMark={() => { setActive(f.id); setMarking(!marking); }} onWhole={() => setMarks(m => ({ ...m, [f.id]: { page, box: [0, 0, 1, 1] } }))} onDecide={(d, v) => decide(f, d, v)} />)}</ol></section>
      <section className="viewer" aria-label="Document"><div className="pages">{view.pages.map(p => <button key={p.pageNo} aria-pressed={p.pageNo === page} onClick={() => setPage(p.pageNo)}>Page {p.pageNo}</button>)}{marking && <span role="status">Drag over the place where this appears.</span>}</div>
        <div ref={sheet} className={`sheet ${marking ? 'marking' : ''}`} style={size && { aspectRatio: `${size.width} / ${size.height}` }} onPointerDown={e => { if (!marking) return; e.preventDefault(); e.currentTarget.setPointerCapture(e.pointerId); const p = spot(e); setDrag({ from: p, to: p }); }} onPointerMove={e => drag && setDrag({ ...drag, to: spot(e) })} onPointerUp={finish} onPointerCancel={() => setDrag(undefined)}>
          <img src={`/api/documents/${id}/pages/${page}`} alt={`Page ${page} of ${view.document.originalName}`} draggable={false} />
          {place && place.page === page && !live && <div className="mark" style={at(place.box)} />}{live && <div className="mark" style={at(live)} />}</div></section></div></main>;
}

function FieldCard({ f, many, decision, active, place, canDecide, marking, onChoose, onMark, onWhole, onDecide }: {
  f: Field; many: boolean; decision?: Decision; active: boolean; place?: Place; canDecide: boolean; marking: boolean; onChoose: () => void; onMark: () => void; onWhole: () => void; onDecide: (d: Decision['decision'], v: string | null) => Promise<void>;
}) {
  const [value, setValue] = useState((decision ? decision.value : f.value) ?? ''), [editing, setEditing] = useState(false), [busy, setBusy] = useState(false), open = active && canDecide && (!decision || editing);
  const changed = value.trim() !== (f.value ?? ''), label = f.label + (many && PER_CHEQUE.has(f.fieldKey) ? ` (cheque ${f.item})` : '');
  const save = async (d: Decision['decision'], v: string | null) => { setBusy(true); await onDecide(d, v); setBusy(false); setEditing(false); };
  return <li className={`field ${active ? 'active' : ''} ${decision ? 'done' : ''}`}><button className="pick" onClick={onChoose} aria-expanded={active}><span>{label}</span><b>{show(f.dataType, decision ? decision.value : f.value)}</b>
      {decision ? <small className="good">{decision.decision === 'CORRECTED' ? 'Corrected' : decision.decision === 'NOT_PRESENT' ? 'Marked as not in this document' : 'Confirmed'}</small> : cautions(f).length > 0 && <small className="look">Look closely</small>}</button>
    {active && <div className="body">{f.verbatim && <p>On the page: <q>{f.verbatim}</q></p>}{f.translation && <p>In English: {f.translation}</p>}{cautions(f).map(c => <p className="caution" key={c}>{c}</p>)}
      {decision && <p className="sub">{decision.confirmedBy}, {decision.confirmedAt.slice(0, 16)}{decision.version > 1 && ` · version ${decision.version}`}{decision.decision === 'CORRECTED' && ` · AI read: ${show(f.dataType, f.value)}`}</p>}
      {decision && canDecide && !editing && <button onClick={() => setEditing(true)}>Change</button>}
      {open && <><label>Value{f.dataType === 'TEXT' ? <textarea rows={value.length > 60 ? 3 : 1} value={value} onChange={e => setValue(e.target.value)} /> : <input type={f.dataType === 'DATE' ? 'date' : 'text'} inputMode={f.dataType === 'DATE' ? undefined : 'decimal'} value={value} onChange={e => setValue(e.target.value)} />}</label>
        <p className="place">{place ? `Marked on page ${place.page}` : 'Not marked on a page yet'} <button className="link" onClick={onMark} aria-pressed={marking}>{marking ? 'Cancel marking' : place ? 'Mark again' : 'Mark the place'}</button> <button className="link" onClick={onWhole}>Use whole page</button></p>
        <div className="actions"><button className="primary" disabled={busy || !value.trim() || !place} onClick={() => save(changed ? 'CORRECTED' : 'CONFIRMED', value.trim())}>{changed ? 'Save correction' : 'Confirm'}</button><button disabled={busy} onClick={() => save('NOT_PRESENT', null)}>Not in this document</button></div></>}</div>}</li>;
}
