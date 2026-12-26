export type Box = [number, number, number, number];
export interface Me { username: string; displayName: string; role: 'CLERK' | 'JUDGE' | 'LAWYER' | 'ADMIN' }
export interface Court { id: string; name: string; highCourt: string }
export interface DocType { key: string; label: string }
export interface CaseRow { id: string; reference: string; title: string; courtName: string; documents: number; confirmed: number }
export type DocStatus = 'UPLOADED' | 'OCR_DONE' | 'OCR_FAILED' | 'AI_PREPARED' | 'AI_REJECTED' | 'TO_CONFIRM' | 'CONFIRMED';
export interface DocRow { id: string; docType: string; originalName: string; pageCount: number; status: DocStatus; statusDetail: string | null; fields: number; decided: number }
export interface CaseView { file: CaseRow; documents: DocRow[] }
export interface Field {
  id: string; fieldKey: string; item: number; label: string; dataType: 'TEXT' | 'DATE' | 'AMOUNT' | 'INTEGER'; value: string | null; verbatim: string | null; translation: string | null;
  pageNo: number | null; box: Box | null; locationSource: 'OCR' | 'AI_ESTIMATE' | 'NONE'; textCheck: 'MATCH' | 'PARTIAL' | 'MISMATCH' | 'NOT_CHECKED'; valueCheck: 'MATCH' | 'MISMATCH' | 'NOT_CHECKED'; note: string | null;
}
export interface Decision { fieldId: string; version: number; decision: 'CONFIRMED' | 'CORRECTED' | 'NOT_PRESENT'; value: string | null; pageNo: number | null; box: Box | null; confirmedBy: string; confirmedAt: string }
export interface DocView {
  document: DocRow; typeLabel: string; caseReference: string; pages: { pageNo: number; width: number; height: number }[]; fields: Field[]; decisions: Decision[];
  warnings: { page: number; quote: string }[] | null;
}
export interface Audit { firstBroken: number | null; entries: { id: number; at: string; actor: string; action: string; entity: string; detail: string; hash: string }[] }

export class ApiError extends Error { constructor(public status: number, message: string) { super(message); } }

const token = () => decodeURIComponent(document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1] ?? '');

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  if (init.method && !token()) await fetch('/api/csrf');
  const res = await fetch('/api' + path, { ...init, headers: { ...init.headers, ...(init.method ? { 'X-XSRF-TOKEN': token() } : {}) } });
  if (!res.ok) {
    const body = await res.json().catch(() => ({}));
    throw new ApiError(res.status, body.error ?? (res.status === 403 ? 'Your role does not allow this.' : res.status === 401 ? 'Please sign in.' : 'Something went wrong. Try again.'));
  }
  return (res.status === 204 ? undefined : await res.json()) as T;
}
export const post = <T,>(path: string, body: unknown) => api<T>(path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });

export type Outcome = 'PASS' | 'FAIL' | 'UNCLEAR';
export interface Rule { id: string; ruleKey: string; title: string; version: number; value: { rows?: [string, string, string][] }; effectiveFrom: string; effectiveTo: string | null; status: 'unverified' | 'verified' | 'disputed'; note: string | null; passageId: string | null; locator: string; text: string; sourceTitle: string; citation: string; url: string; retrievedOn: string }
export interface CheckResult { id: string; checkKey: string; chequeNo: string | null; title: string; outcome: Outcome; summary: string }
export interface CheckStep { checkId: string; readingNo: number; readingLabel: string; readingOutcome: Outcome; stepNo: number; description: string; resultDate: string | null; ruleId: string | null; documentId: string | null; pageNo: number | null }
export interface ChecksView {
  file: { reference: string; title: string; courtName: string }; stale: boolean; unconfirmed: number; results: CheckResult[]; steps: CheckStep[]; rules: Rule[];
  run: { version: number; runBy: string; runAt: string; settlement: { when: string; percent: number; extra: number; total: number }[]; applicable: { key: string; title: string; answer: string; steps: { text: string; date: string | null; rule: string | null; field: string | null }[] }[] } | null;
}
export interface Holiday { id: string; courtId: string; day: string; name: string; open: boolean; status: Rule['status']; citation: string; url: string }
export interface Hit { passageId: string; sourceTitle: string; citation: string; kind: string; locator: string; heading: string | null; snippet: string; status: Rule['status']; inForceFrom: string; inForceTo: string | null; exact: boolean }
export interface Hits { acts: Hit[]; judgments: Hit[]; judgmentsFirst: boolean }
export interface Passage { id: string; sourceTitle: string; citation: string; kind: string; locator: string; heading: string | null; text: string; page: number; url: string; retrievedOn: string; status: Rule['status']; inForceFrom: string; inForceTo: string | null; previous: string | null; next: string | null }
export interface LibrarySource { id: string; kind: string; title: string; citation: string; url: string; retrievedOn: string; sha256: string; inForceFrom: string; inForceTo: string | null; status: Rule['status']; passages: number; first: string }
export interface Review { targetId: string; decision: 'CONFIRMED' | 'PROBLEM'; note: string | null; reviewer: string; at: string }
export interface Law { rules: Rule[]; holidays: Holiday[]; sources: LibrarySource[]; reviews: Review[] }
export interface Citation { text: string; status: string; blocked: boolean; message: string; passageId: string | null; source: string | null; place: string | null }
export interface CitationReport { citations: Citation[]; quotes: Citation[]; blocked: boolean }

export type Side = 'COMPLAINANT' | 'ACCUSED';
export type Stage = 'FRAME' | 'RESEARCH' | 'DRAFT' | 'LEAD' | 'REBUTTAL' | 'SUPPORT' | 'ANALYSIS' | 'ANALYSIS_CHECK' | 'CRITIC' | 'ORDER' | 'ORDER_CHECK';
export interface Argument { id: string; issueId: string; side: Side; rebuttal: boolean; stance: 'ARGUES' | 'CONCEDES'; text: string; gaps: string[] }
export type Support = 'UNCHECKED' | 'YES' | 'NO' | 'RESOLVED_BY_PERSON';
export interface ArgClaim { id: string; argumentId: string | null; homeId: string; part: string | null; label: string; text: string; defence: string | null; blocked: boolean; whole: Support; wholeNote: string | null; settledBy: string | null; settledReason: string | null; answers: string | null }
export interface CaseCite { id: string; claimId: string; targetId: string | null; kind: 'LAW' | 'FACT' | 'CHECK' | 'FINDING' | null; label: string; quote: string; dataType: Field['dataType'] | null; ok: boolean; problem: string | null; supports: Support; supportNote: string | null; documentId: string | null; passageId: string | null }
export interface Event { date: string; what: string; refs: string[]; documentId: string; fieldId: string }
export interface ArgumentsView {
  file: { reference: string; title: string; courtName: string }; version: number; startedBy: string | null; startedAt: string | null; stale: boolean; complete: boolean; canStart: boolean; cannotStart: string | null;
  stages: { stage: Stage; side: Side | null; status: 'PREPARED' | 'IMPORTED' | 'REJECTED' | 'CANCELLED'; error: string | null; model: string; agentRef: string | null; filesGiven: string[]; filesOpened: string[]; usedWorkOf: string[] }[];
  chronology: Event[]; issues: { id: string; issueNo: number; question: string; why: string }[]; arguments: Argument[]; claims: ArgClaim[]; citations: CaseCite[];
  defences: { key: string; side: Side; status: string; issueId: string; reason: string }[]; defenceNames: Record<string, string>;
}

export type Answer = 'YES' | 'NO' | 'OPEN';
export type Outcome2 = 'CONVICT' | 'ACQUIT' | 'DISMISS' | 'PROCEED';
export type NoteKind = 'UNSUPPORTED' | 'WRONG_CITATION' | 'PERSON_COMMENT' | 'MISSED_ARGUMENT' | 'MISSED_DEFENCE' | 'ONE_SIDED';
export interface AnalysisView {
  file: { reference: string; title: string; courtName: string }; version: number; stale: boolean; ready: boolean; waiting: number; viewShown: boolean; canContinue: boolean; canJudge: boolean;
  issues: { id: string; issueNo: number; question: string; why: string }[]; analysis: { id: string; issueId: string; answer: Answer | null; openQuestions: string[] }[]; claims: ArgClaim[]; citations: CaseCite[];
  notes: { id: string; kind: NoteKind; issueNo: number | null; claim: string | null; defence: string | null; text: string }[]; checks: { kind: 'ISSUE' | 'DEFENCE'; key: string; ok: boolean; reason: string }[];
  findings: { id: string; issueId: string; version: number; response: string; answer: Answer; finding: string; reason: string; judge: string; recordedAt: string }[];
  decision: { version: number; outcome: Outcome2; reason: string; judge: string; stands: boolean } | null; orderStep: string | null; defenceNames: Record<string, string>;
}
export interface DraftPoint { text: string; sources: { label: string; kind: string; quote?: string; passage_id?: string; document_id?: string; field_id?: string }[] }
export interface DraftView {
  file: { reference: string; title: string; courtName: string }; versions: { version: number; madeBecause: string; createdAt: string; hasFindings: boolean; hasOrder: boolean }[]; version: number; label: string | null; current: boolean;
  body: { title: string; court: string; reference: string; facts: { paper: string; detail: string; value: string; data_type: Field['dataType']; document_id: string; field_id?: string }[]; checks: { title: string; cheque?: string; outcome: Outcome; summary: string }[]; issues: { no: number; question: string }[];
    arguments: { issue_no: number; complainant: { conceded: boolean; points: DraftPoint[] }; accused: { conceded: boolean; points: DraftPoint[] } }[];
    analysis: { issue_no: number; for_complainant: DraftPoint[]; for_accused: DraftPoint[]; law: DraftPoint[]; open_questions: string[] }[]; left_out: number } | null;
  findings: { issue_no: number; answer: Answer; finding: string; reason: string }[] | null;
  order: { outcome: Outcome2; sentence: string; judge_reason: string; facts: DraftPoint[]; directions: DraftPoint[]; reasons: { issue_no: number; points: DraftPoint[] }[]; left_out: number;
    options: { option: { title: string; months: number; fine: number; compensation: number }; for: DraftPoint[]; against: DraftPoint[] }[]; passed?: Sentence; limits?: { most_months: number; largest_fine?: number; notes: string[] } } | null;
}

export interface Sentence { months: number; fine: number; compensation: number; terms?: string | null; reason: string; judge: string }
export type ActionKind = 'ACCEPT' | 'FRESH_EVALUATION' | 'HUMAN_HEARING' | 'MORE_EVIDENCE' | 'REOPEN';
export type CaseState = 'OPEN' | 'ACCEPTED' | 'HEARING' | 'EVIDENCE';
export interface DeskView {
  file: { reference: string; title: string; courtName: string }; state: CaseState; actions: { version: number; action: ActionKind; instructions: string | null; round: number | null; draftVersion: number | null; judge: string; at: string }[];
  rounds: { version: number; startedBy: string; startedAt: string; askedFor: string | null; ready: boolean }[]; facts: { fieldId: string; documentId: string; docType: string; paper: string; label: string; dataType: Field['dataType']; item: number; value: string }[];
  chronology: Event[]; sentence: (Sentence & { version: number; recordedAt: string }) | null; cannotRestart: string | null; waiting: number;
}
export interface TraceView {
  runs: { id: string; round: number | null; stage: Stage | 'EXTRACT'; side: Side | null; documentName: string | null; agent: string; model: string; status: 'PREPARED' | 'IMPORTED' | 'REJECTED' | 'CANCELLED'; error: string | null; agentRef: string | null; promptSha256: string; inputSha256: string; outputSha256: string | null; createdAt: string; finishedAt: string | null; startedBy: string; given: string | null; opened: string | null; used: string | null }[];
  people: { at: string; who: string; what: string; detail: string | null }[];
}
export interface RunDetail { id: string; prompt: string; output: unknown; withheld: boolean }
