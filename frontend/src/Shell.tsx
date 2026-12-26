// The frame around every page, with the manners of a government service. It carries no emblem and claims no authority.
import { useEffect, useState, type ReactNode } from 'react';
import type { Me } from './api';

const sizes = [['A−', 'Decrease text size'], ['A', 'Normal text size'], ['A+', 'Increase text size']];
const saved = (key: string, fallback: number) => Number(localStorage.getItem(key) ?? fallback);

function Access() {
  const [size, setSize] = useState(() => saved('text-size', 1)), [contrast, setContrast] = useState(() => saved('contrast', 0));
  useEffect(() => { document.documentElement.dataset.size = String(size); localStorage.setItem('text-size', String(size)); }, [size]);
  useEffect(() => { document.documentElement.dataset.contrast = String(contrast); localStorage.setItem('contrast', String(contrast)); }, [contrast]);
  return <div className="access"><button className="skip" onClick={() => document.querySelector('main')?.focus()}>Skip to main content</button>
    <span className="sizes" role="group" aria-label="Text size">{sizes.map(([face, name], i) => <button key={name} aria-pressed={size === i} aria-label={name} onClick={() => setSize(i)}>{face}</button>)}</span>
    <button aria-pressed={contrast === 1} onClick={() => setContrast(1 - contrast)}>High contrast</button></div>;
}

export function Shell({ me, at, signOut, children }: { me?: Me; at?: string; signOut?: () => void; children: ReactNode }) {
  useEffect(() => { const main = document.querySelector('main'); if (main) main.tabIndex = -1; });
  const here = (name: string) => at === name ? 'page' as const : undefined;
  return <div className="shell"><Access />
    <header className="site"><a className="brand" href="#/"><b>NyayaFlow <span lang="hi">न्यायफ़्लो</span></b><small>Cheque complaints under Section 138, Delhi and Gurugram</small></a><span className="tag">Synthetic cases only</span></header>
    {me && <nav className="main-nav" aria-label="Main"><a href="#/" aria-current={here('cases')}>Cases</a><a href="#/law" aria-current={here('law')}>Law library</a>{me.role === 'ADMIN' && <a href="#/audit" aria-current={here('audit')}>Audit log</a>}
      <span className="who">{me.displayName}</span><button onClick={signOut}>Sign out</button></nav>}
    {children}
    <footer className="site-foot"><p><b>A demonstration on invented cases.</b> Not a website of any court or government. An AI-assisted draft is not a judgment.</p></footer></div>;
}

/** The top of every case page: the file's cover, then the same three places in the same order. */
export function Cover({ reference, title, court, at, children }: { reference: string; title: string; court: string; at?: 'papers' | 'checks' | 'desk'; children?: ReactNode }) {
  return <div className="file"><div className="cover"><div><p className="number">{reference}</p><h1>{title}</h1><p className="court">{court}</p></div>{children}</div>
    {at && <nav className="case-nav" aria-label="This case">{([['papers', '', 'Papers'], ['checks', '/checks', 'Checklist'], ['desk', '/summary', 'Case desk']] as const).map(([key, path, name]) => <a key={key} href={`#/cases/${reference}${path}`} aria-current={at === key ? 'page' : undefined}>{name}</a>)}</nav>}</div>;
}
