import { StrictMode, useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { api, ApiError, post, type Audit, type CaseRow, type CaseView, type Court, type DocType, type Me } from './api';
import { Checks } from './Checks';
import { Desk, type Tab } from './Desk';
import { Confirm } from './Confirm';
import { LawPages } from './Library';
import { statusText } from './logic';
import './style.css';

export const Notice = ({ children, tone = 'bad' }: { children: ReactNode; tone?: 'bad' | 'warn' | 'good' }) => <p className={`notice ${tone}`} role={tone === 'bad' ? 'alert' : 'status'}>{children}</p>;
const message = (e: unknown) => e instanceof Error ? e.message : 'Something went wrong';

function useRoute() {
  const [hash, setHash] = useState(location.hash);
  useEffect(() => { const f = (e: HashChangeEvent) => { setHash(location.hash); const desk = (u: string) => u.match(/#\/cases\/([^/]+)\/(?:summary|analysis|draft|arguments|trace)$/)?.[1]; if (!desk(e.newURL) || desk(e.newURL) !== desk(e.oldURL)) scrollTo(0, 0); else { const t = document.querySelector('.tabs'); if (t && t.getBoundingClientRect().top < 0) t.scrollIntoView(); } }; addEventListener('hashchange', f); return () => removeEventListener('hashchange', f); }, []);
  return hash.replace(/^#\/?/, '').split('/').map(decodeURIComponent);
}

function SignIn({ onDone }: { onDone: () => void }) {
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    try { await api('/login', { method: 'POST', body: new URLSearchParams({ username: String(form.get('username')), password: String(form.get('password')) }) }); await api('/csrf'); onDone(); }
    catch (x) { setError(x instanceof ApiError && x.status === 401 ? 'That user name or password is not right.' : message(x)); }
  }
  return <main className="signin"><h1>NyayaFlow</h1><p>Case preparation for Section 138 complaints. Synthetic cases only.</p>
    <form onSubmit={submit}>{error && <Notice>{error}</Notice>}<label>User name<input name="username" autoComplete="username" required autoFocus /></label><label>Password<input name="password" type="password" autoComplete="current-password" required /></label><button className="primary">Sign in</button></form></main>;
}

function Cases({ me }: { me: Me }) {
  const [rows, setRows] = useState<CaseRow[]>(), [courts, setCourts] = useState<Court[]>([]), [open, setOpen] = useState(false), [error, setError] = useState('');
  useEffect(() => { api<CaseRow[]>('/cases').then(setRows, e => setError(message(e))); api<Court[]>('/courts').then(setCourts, () => {}); }, []);
  async function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = new FormData(e.currentTarget), reference = String(f.get('reference')).trim().toUpperCase();
    try { await post('/cases', { reference, title: f.get('title'), courtId: f.get('courtId'), synthetic: f.get('synthetic') === 'on' }); location.hash = `#/cases/${reference}`; } catch (x) { setError(message(x)); }
  }
  return <main><div className="head"><h1>Cases</h1>{me.role === 'CLERK' && <button className="primary" onClick={() => setOpen(!open)} aria-expanded={open}>New case</button>}</div>
    {error && <Notice>{error}</Notice>}
    {open && <form className="panel grid" onSubmit={create}><label>Case number<input name="reference" placeholder="DL-2026-010" pattern="[A-Za-z0-9][A-Za-z0-9\-]{2,39}" required /></label><label>Title<input name="title" placeholder="Complainant v. Accused" maxLength={200} required /></label>
      <label>Court<select name="courtId" required>{courts.map(c => <option key={c.id} value={c.id}>{c.name}</option>)}</select></label><label className="check"><input type="checkbox" name="synthetic" required /> This is an invented case, not a real one</label><button className="primary">Create case</button></form>}
    {rows && (rows.length ? <ul className="rows">{rows.map(c => <li key={c.id}><a href={`#/cases/${c.reference}`}><b>{c.reference}</b><span className="grow">{c.title}<small>{c.courtName}</small></span><span className="count">{c.confirmed} of {c.documents} papers confirmed</span></a></li>)}</ul> : <p>No cases yet.</p>)}</main>;
}

function Case({ reference, me }: { reference: string; me: Me }) {
  const [view, setView] = useState<CaseView>(), [types, setTypes] = useState<DocType[]>([]), [error, setError] = useState(''), [busy, setBusy] = useState(false), clerk = me.role === 'CLERK';
  const load = useCallback(() => api<CaseView>(`/cases/${encodeURIComponent(reference)}`).then(setView, e => setError(message(e))), [reference]);
  useEffect(() => { load(); api<DocType[]>('/document-types').then(setTypes, () => {}); }, [load]);
  const docs = view?.documents ?? [], waiting = docs.filter(d => d.status === 'AI_PREPARED').length, ready = docs.filter(d => d.status === 'OCR_DONE' || d.status === 'AI_REJECTED').length, moving = waiting > 0 || docs.some(d => d.status === 'UPLOADED');
  useEffect(() => { if (!moving) return; const t = setInterval(load, 3000); return () => clearInterval(t); }, [moving, load]);
  const act = async (f: () => Promise<unknown>) => { setBusy(true); setError(''); try { await f(); await load(); } catch (x) { setError(message(x)); } finally { setBusy(false); } };
  function upload(e: FormEvent<HTMLFormElement>) { e.preventDefault(); const form = e.currentTarget; act(async () => { await api(`/cases/${encodeURIComponent(reference)}/documents`, { method: 'POST', body: new FormData(form) }); form.reset(); }); }
  if (!view) return <main>{error ? <Notice>{error}</Notice> : <p>Loading…</p>}</main>;
  const command = `/run-case ${reference}`;
  return <main><a href="#/">All cases</a><div className="head"><div><h1>{view.file.title}</h1><p className="sub">{reference} · {view.file.courtName}</p></div>{clerk && ready > 0 && <button className="primary" disabled={busy} onClick={() => act(() => post(`/cases/${encodeURIComponent(reference)}/prepare`, {}))}>Prepare AI reading ({ready})</button>}</div>
    {error && <Notice>{error}</Notice>}
    {docs.some(d => d.decided > 0) && <p className="actions"><a className="button" href={`#/cases/${reference}/summary`}>Open the case desk</a><a className="button" href={`#/cases/${reference}/checks`}>Open checklist</a><a className="button" href={`#/cases/${reference}/arguments`}>Open arguments</a></p>}
    {waiting > 0 && <div className="panel run"><b>{waiting} {waiting === 1 ? 'paper is' : 'papers are'} waiting for Claude Code</b><p>In Claude Code, opened on this project folder, type:</p><code>{command}</code><p className="sub">This runs on your own Claude plan. Results appear here on their own.</p></div>}
    <ul className="rows">{docs.map(d => { const label = types.find(t => t.key === d.docType)?.label ?? d.docType, inside = <><span className="grow"><b>{label}</b><small>{d.originalName}{d.pageCount > 0 && ` · ${d.pageCount} ${d.pageCount === 1 ? 'page' : 'pages'}`}</small>{d.statusDetail && <small className="badtext">{d.statusDetail}</small>}</span><span className={`status ${d.status}`}>{statusText[d.status]}{d.status === 'TO_CONFIRM' && ` · ${d.decided} of ${d.fields}`}</span></>;
      return <li key={d.id}>{d.pageCount > 0 ? <a href={`#/documents/${d.id}`}>{inside}</a> : <div>{inside}</div>}</li>; })}</ul>
    {docs.length === 0 && <p>No papers yet.</p>}
    {clerk && <form className="panel grid" onSubmit={upload}><h2>Add a paper</h2><label>Type<select name="type" required defaultValue=""><option value="" disabled>Choose…</option>{types.map(t => <option key={t.key} value={t.key}>{t.label}</option>)}</select></label><label>File (PDF, PNG or JPEG, up to 20 MB)<input type="file" name="file" accept=".pdf,.png,.jpg,.jpeg" required /></label><button disabled={busy}>Upload</button></form>}</main>;
}

function AuditPage() {
  const [log, setLog] = useState<Audit>(), [error, setError] = useState('');
  useEffect(() => { api<Audit>('/audit').then(setLog, e => setError(message(e))); }, []);
  return <main><h1>Audit log</h1>{error && <Notice>{error}</Notice>}{log && <>{log.firstBroken === null ? <Notice tone="good">Every entry is intact.</Notice> : <Notice>The log has been altered at entry {log.firstBroken}.</Notice>}
    <div className="scroll"><table><thead><tr><th>No.</th><th>Time</th><th>Who</th><th>Action</th><th>Detail</th></tr></thead><tbody>{log.entries.map(e => <tr key={e.id}><td>{e.id}</td><td className="nowrap">{e.at.slice(0, 19)}</td><td>{e.actor}</td><td>{e.action}</td><td className="detail">{e.detail}</td></tr>)}</tbody></table></div></>}</main>;
}

function App() {
  const [me, setMe] = useState<Me | null>(), route = useRoute();
  const load = useCallback(() => api<Me>('/me').then(setMe, () => setMe(null)), []);
  useEffect(() => { load(); }, [load]);
  if (me === undefined) return null;
  if (me === null) return <SignIn onDone={load} />;
  return <><header><a className="brand" href="#/">NyayaFlow</a><span className="tag">Synthetic cases only</span><nav><a href="#/law">Law library</a>{me.role === 'ADMIN' && <a href="#/audit">Audit log</a>}<span>{me.displayName}</span><button className="link" onClick={async () => { await api('/logout', { method: 'POST' }); location.hash = ''; setMe(null); }}>Sign out</button></nav></header>
    {route[0] === 'cases' && route[1] && ['summary', 'analysis', 'draft', 'arguments', 'trace'].includes(route[2]) ? <Desk key={route[1]} reference={route[1]} tab={route[2] as Tab} me={me} /> : route[0] === 'cases' && route[1] && route[2] === 'checks' ? <Checks key={route[1]} reference={route[1]} canRun={me.role === 'CLERK' || me.role === 'JUDGE'} /> : route[0] === 'law' ? <LawPages page={route[1] || 'search'} id={route[2]} lawyer={me.role === 'LAWYER'} /> : route[0] === 'cases' && route[1] ? <Case key={route[1]} reference={route[1]} me={me} /> : route[0] === 'documents' && route[1] ? <Confirm key={route[1]} id={route[1]} canDecide={me.role === 'CLERK'} /> : route[0] === 'audit' ? <AuditPage /> : <Cases me={me} />}</>;
}

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);
