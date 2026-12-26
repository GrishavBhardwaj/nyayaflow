import type { ActionKind, AnalysisView, Answer, ArgClaim, Box, CaseCite, CaseState, CheckStep, Decision, DeskView, DocStatus, DraftView, Field, NoteKind, Outcome, Outcome2, Rule, Sentence, Side, Stage } from './api';

/** Turns a drag on the page (in either direction) into a box, or null when it was only a click. */
export function dragBox(a: [number, number], b: [number, number]): Box | null {
  const clamp = (n: number) => Math.min(1, Math.max(0, Math.round(n * 10000) / 10000));
  const box: Box = [clamp(Math.min(a[0], b[0])), clamp(Math.min(a[1], b[1])), clamp(Math.max(a[0], b[0])), clamp(Math.max(a[1], b[1]))];
  return box[2] - box[0] < 0.005 || box[3] - box[1] < 0.003 ? null : box;
}

/** Plain-language reasons to look twice at a field. */
export function cautions(f: Field): string[] {
  const out: string[] = [];
  if (f.value !== null) {
    if (f.textCheck === 'MISMATCH') out.push('The text reader saw something different here. Compare with the page.');
    if (f.textCheck === 'PARTIAL') out.push('The text reader saw nearly, but not exactly, the same words.');
    if (f.valueCheck === 'MISMATCH') out.push('The value does not agree with the words quoted from the page.');
    if (f.locationSource === 'AI_ESTIMATE') out.push('The position is the AI\'s estimate. Check it.');
    if (f.locationSource === 'NONE') out.push('No position given. Mark where it appears.');
  }
  if (f.note) out.push(f.note);
  return out;
}

export function show(type: Field['dataType'], value: string | null): string {
  if (value === null) return 'Not in this document';
  if (type === 'DATE') { const [y, m, d] = value.split('-'); return `${d}/${m}/${y}`; }
  if (type === 'AMOUNT') return '₹' + Number(value).toLocaleString('en-IN', { maximumFractionDigits: 2 });
  return value;
}

export const latest = (decisions: Decision[], fieldId: string) => decisions.filter(d => d.fieldId === fieldId).sort((a, b) => b.version - a.version)[0];

export const statusText: Record<DocStatus, string> = {
  UPLOADED: 'Reading text…', OCR_DONE: 'Ready for AI reading', OCR_FAILED: 'Could not be read', AI_PREPARED: 'Waiting for Claude Code', AI_REJECTED: 'AI answer rejected', TO_CONFIRM: 'Needs confirming', CONFIRMED: 'Confirmed',
};

export const outcomeText: Record<Outcome, string> = { PASS: 'Met', FAIL: 'Not met', UNCLEAR: 'Needs a person' };

/** "Fri 1 May 2026". The weekday matters when a last day falls on a holiday. */
export function longDate(iso: string): string {
  const d = new Date(iso + 'T00:00:00Z'), part = (o: Intl.DateTimeFormatOptions) => d.toLocaleDateString('en-GB', { ...o, timeZone: 'UTC' });
  return `${part({ weekday: 'short' })} ${d.getUTCDate()} ${part({ month: 'short' })} ${d.getUTCFullYear()}`;
}

/** Splits one check's steps into its separate ways of counting, in order. */
export function readings(steps: CheckStep[], checkId: string): CheckStep[][] {
  const out = new Map<number, CheckStep[]>();
  for (const s of steps) if (s.checkId === checkId) out.set(s.readingNo, [...(out.get(s.readingNo) ?? []), s]);
  return [...out.entries()].sort((a, b) => a[0] - b[0]).map(([, list]) => list.sort((a, b) => a.stepNo - b.stepNo));
}

export const reviewText: Record<Rule['status'], string> = { unverified: 'Unverified', verified: 'Verified', disputed: 'Problem reported' };

export function tally(items: { status: Rule['status'] }[]): Record<Rule['status'], number> {
  const out = { unverified: 0, verified: 0, disputed: 0 };
  for (const i of items) out[i.status]++;
  return out;
}

export const sideName: Record<Side, string> = { COMPLAINANT: 'Complainant', ACCUSED: 'Accused' };
export const stageName: Record<Stage, string> = { FRAME: 'Issues framed', RESEARCH: 'Research', DRAFT: 'First draft', LEAD: 'Final argument', REBUTTAL: 'Rebuttal', SUPPORT: 'Sources checked', ANALYSIS: 'Neutral analysis', ANALYSIS_CHECK: 'Analysis sources checked', CRITIC: 'Critic', ORDER: 'Draft order', ORDER_CHECK: 'Draft sources checked' };
export const answerText: Record<Answer, string> = { YES: 'Yes', NO: 'No', OPEN: 'Cannot be decided on this record' };
export const outcomes: Record<Outcome2, string> = { CONVICT: 'Convict the accused', ACQUIT: 'Acquit the accused', DISMISS: 'Dismiss the complaint', PROCEED: 'Let the case go on' };
export const noteText: Record<NoteKind, string> = { UNSUPPORTED: 'Not supported', WRONG_CITATION: 'Wrong citation', PERSON_COMMENT: 'Comments on a person', MISSED_ARGUMENT: 'Missed argument', MISSED_DEFENCE: 'Missed defence', ONE_SIDED: 'One-sided' };

/** Where a point stands with its sources. Only "checked" and "settled" points can go into a draft. */
export function standing(c: ArgClaim, cites: CaseCite[]): { state: 'blocked' | 'waiting' | 'checked' | 'settled'; canSettle: boolean } {
  if (cites.some(k => !k.ok)) return { state: 'blocked', canSettle: false };
  if (!c.blocked) return { state: c.settledBy ? 'settled' : 'checked', canSettle: false };
  return c.whole === 'UNCHECKED' ? { state: 'waiting', canSettle: false } : { state: 'blocked', canSettle: true };
}

export const stateText: Record<CaseState, string> = { OPEN: 'Open', ACCEPTED: 'Draft accepted', HEARING: 'Waiting for a hearing', EVIDENCE: 'Waiting for evidence' };
export const actionText: Record<ActionKind, { button: string; explain: string; ask: string; confirm: string }> = {
  ACCEPT: { button: 'Accept the draft', explain: 'This closes the case here. Nothing can change until a judge reopens it. The text stays a draft: signing and issuing an order happens outside this app.', ask: 'Note (optional)', confirm: 'Accept this version' },
  FRESH_EVALUATION: { button: 'Ask for a fresh evaluation', explain: 'New agents start again from the confirmed facts. They get your words below, the same for both sides, and nothing from this round. This round stays on record. You will record new findings.', ask: 'What should they look at?', confirm: 'Start the fresh evaluation' },
  HUMAN_HEARING: { button: 'Call a hearing', explain: 'Findings and decisions wait until you reopen the case. No notice is sent to anyone.', ask: 'What is the hearing for?', confirm: 'Call the hearing' },
  MORE_EVIDENCE: { button: 'Ask for more evidence', explain: 'Findings and decisions wait until you reopen the case. The registry can add and confirm papers meanwhile. No notice is sent to anyone.', ask: 'What is needed, and from whom?', confirm: 'Ask for it' },
  REOPEN: { button: 'Reopen the case', explain: 'Everything recorded so far is kept.', ask: 'Why is it reopened?', confirm: 'Reopen' },
};

export function sentenceText(s: Sentence): string {
  const money = (n: number) => show('AMOUNT', `${n}`), parts = [s.months ? `${s.months} ${s.months === 1 ? 'month' : 'months'} in jail` : '', s.fine ? `a fine of ${money(s.fine)}` : '', s.compensation ? `compensation of ${money(s.compensation)}${s.fine ? ' out of the fine' : ''}` : ''].filter(Boolean);
  return `Sentence: ${[parts.join(', '), s.terms?.replace(/\.$/, '')].filter(Boolean).join('. ')}.`;
}

/** The one thing the case is waiting for, and whether the draft can be accepted. */
export function nextStep(d: DeskView, a?: AnalysisView, w?: DraftView): { text: string; tab?: 'analysis' | 'draft' | 'arguments'; link?: string; run?: boolean; ready: boolean } {
  const no = (text: string, tab?: 'analysis' | 'draft' | 'arguments', link?: string, run?: boolean) => ({ text, tab, link, run, ready: false }), last = d.actions.find(x => x.action !== 'FRESH_EVALUATION');
  if (d.state === 'ACCEPTED') return no(`${last!.judge} accepted draft version ${last!.draftVersion}.`, 'draft', 'Read it');
  if (d.state !== 'OPEN') return no(d.state === 'HEARING' ? 'Waiting for a hearing.' : 'Waiting for more evidence.');
  if (d.rounds.length === 0) return no(d.cannotRestart ?? 'The arguments have not been prepared yet.', 'arguments', 'Prepare them');
  if (a?.stale) return no('A fact or rule has changed since this round. A new round is needed.', 'arguments', 'Start one');
  if (d.waiting > 0) return no(`${d.waiting} agent ${d.waiting === 1 ? 'job is' : 'jobs are'} waiting for Claude Code.`, undefined, undefined, true);
  if (!a?.ready) return no('An agent step was refused.', 'arguments', 'See which');
  const open = a.issues.filter(i => !a.findings.some(f => f.issueId === i.id)).length;
  if (open > 0) return no(`${open} of ${a.issues.length} findings are still to be recorded.`, 'analysis', 'Record them');
  if (!a.decision) return no('Every finding is recorded. Now decide what the case comes to.', 'analysis', 'Decide');
  if (!a.decision.stands) return no('A finding has changed, so the outcome must be decided again.', 'analysis', 'Decide');
  if (!w?.order) return no('The draft order was refused.', 'arguments', 'Prepare it again');
  if (a.decision.outcome === 'CONVICT' && !w.order.passed) return no('The sentence is still to be recorded.', 'draft', 'Record it');
  return { text: 'The draft is complete. Read it, then accept it or ask for something else.', tab: 'draft', link: 'Read it', ready: w.current };
}

/** Marks the quoted words inside a passage. Like the database, it compares letters and digits only, and honours [...] gaps. */
export function marked(text: string, quote: string): { text: string; hit: boolean }[] {
  const at: number[] = [], plain = [...text.matchAll(/[\p{L}\p{N}\p{M}]/gu)].map(m => { for (let i = 0; i < m[0].length; i++) at.push(m.index); return m[0].toLowerCase().slice(0, m[0].length); }).join(''), ranges: [number, number][] = [];
  let from = 0;
  for (const part of quote.split(/\[\s*(?:\.\.\.|…)\s*\]/)) {
    const want = (part.toLowerCase().match(/[\p{L}\p{N}\p{M}]/gu) ?? []).join(''), i = want ? plain.indexOf(want, from) : -1;
    if (i >= 0) { ranges.push([at[i], at[i + want.length - 1] + 1]); from = i + want.length; }
  }
  const out: { text: string; hit: boolean }[] = [];
  let end = 0;
  for (const [a, b] of ranges) { if (a > end) out.push({ text: text.slice(end, a), hit: false }); out.push({ text: text.slice(a, b), hit: true }); end = b; }
  if (end < text.length) out.push({ text: text.slice(end), hit: false });
  return out;
}
