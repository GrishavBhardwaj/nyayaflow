import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { api, type DocRow, type DocView, type Passage } from './api';
import { latest, marked, show } from './logic';

/** What the panel beside the draft is showing: a place on a paper, or a passage of law. */
export type Target = { doc: string; field?: string } | { passage: string; quote?: string };
export const Pane = createContext<((t: Target) => void) | null>(null);

/** A link to a source. Beside the draft it opens in the panel; elsewhere it opens its own page. */
export function Source({ doc, field, passage, quote, children }: { doc?: string | null; field?: string | null; passage?: string | null; quote?: string; children: ReactNode }) {
  const open = useContext(Pane), target: Target | null = passage ? { passage, quote } : doc ? { doc, field: field ?? undefined } : null;
  if (!target) return <>{children}</>;
  return <a href={passage ? `#/law/passage/${passage}` : `#/documents/${doc}`} onClick={e => { if (open && !e.ctrlKey && !e.metaKey && !e.shiftKey) { e.preventDefault(); open(target); } }}>{children}</a>;
}

function Paper({ id, field }: { id: string; field?: string }) {
  const [view, setView] = useState<DocView>(), [page, setPage] = useState(1), [error, setError] = useState(''), sheet = useRef<HTMLDivElement>(null);
  const f = view?.fields.find(x => x.id === field), d = f && latest(view!.decisions, f.id), box = d?.box ?? f?.box, at = d?.pageNo ?? f?.pageNo;
  useEffect(() => { setView(undefined); setPage(1); api<DocView>(`/documents/${id}`).then(setView, e => setError(e instanceof Error ? e.message : 'Could not open this paper')); }, [id]);
  useEffect(() => { if (at) setPage(at); }, [at, field]);
  const reveal = () => { sheet.current?.querySelector('.mark')?.scrollIntoView({ block: 'center', inline: 'center' }); }; // braces matter: newer browsers return a promise here, and React would take it for a clean-up
  useEffect(reveal, [view, field, page]);
  if (!view) return <p>{error || 'Loading…'}</p>;
  const size = view.pages.find(p => p.pageNo === page), value = d ? d.value : f?.value;
  return <>{f && <p className="caption" role="status"><b>{f.label}:</b> {show(f.dataType, value ?? null)}{f.verbatim && f.verbatim !== value && <> <span className="sub">On the page: <q>{f.verbatim}</q></span></>}{!box && <span className="sub"> No place is marked for this detail.</span>}</p>}
    {view.pages.length > 1 && <div className="pages">{view.pages.map(p => <button key={p.pageNo} aria-pressed={p.pageNo === page} onClick={() => setPage(p.pageNo)}>Page {p.pageNo}</button>)}</div>}
    <div ref={sheet} className="sheet" style={size && { aspectRatio: `${size.width} / ${size.height}` }}><img src={`/api/documents/${id}/pages/${page}`} alt={`Page ${page} of ${view.document.originalName}`} onLoad={reveal} />
      {box && at === page && <div className="mark" style={{ left: `${box[0] * 100}%`, top: `${box[1] * 100}%`, width: `${(box[2] - box[0]) * 100}%`, height: `${(box[3] - box[1]) * 100}%` }} />}</div></>;
}

function LawPassage({ id, quote }: { id: string; quote?: string }) {
  const [p, setP] = useState<Passage>(), [error, setError] = useState(''), body = useRef<HTMLDivElement>(null);
  useEffect(() => { setP(undefined); api<Passage>(`/law/passages/${id}`).then(setP, e => setError(e instanceof Error ? e.message : 'Could not open this passage')); }, [id]);
  useEffect(() => { body.current?.querySelector('mark')?.scrollIntoView({ block: 'center' }); }, [p, quote]);
  if (!p) return <p>{error || 'Loading…'}</p>;
  return <div ref={body} className="lawtext"><p><b>{p.sourceTitle}, {p.locator}</b></p><p className="sub">{p.citation}. {p.status === 'verified' ? 'Checked by a lawyer.' : 'Not yet checked by a lawyer.'} <a href={`#/law/passage/${id}`}>Open in the library</a></p>
    <p className="passage">{marked(p.text, quote ?? '').map((x, i) => x.hit ? <mark key={i}>{x.text}</mark> : x.text)}</p></div>;
}

export function Papers({ docs, types, target, onPick, onClose }: { docs: DocRow[]; types: Record<string, string>; target: Target | null; onPick: (t: Target) => void; onClose: () => void }) {
  const doc = target && 'doc' in target ? target.doc : '';
  return <section className={`papers ${target ? 'open' : ''}`} aria-label="Papers and law">
    <div className="papers-head"><label><span className="hide">Paper</span><select value={doc} onChange={e => onPick({ doc: e.target.value })}><option value="" disabled>{target ? 'Law' : 'Choose a paper'}</option>{docs.map(d => <option key={d.id} value={d.id}>{types[d.docType] ?? d.docType} ({d.originalName})</option>)}</select></label><button className="close" onClick={onClose}>Close</button></div>
    <div className="papers-body">{!target ? <p className="sub">Choose a paper, or select any source in the text to see it here.</p> : 'doc' in target ? <Paper id={target.doc} field={target.field} /> : <LawPassage id={target.passage} quote={target.quote} />}</div></section>;
}
