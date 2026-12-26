import { expect, test } from 'vitest';
import type { Field } from './api';
import { cautions, dragBox, latest, longDate, readings, show, tally, marked, nextStep, sentenceText, standing } from './logic';

const field: Field = { id: '1', fieldKey: 'k', item: 1, label: 'L', dataType: 'TEXT', value: 'x', verbatim: 'x', translation: null, pageNo: 1, box: [0, 0, 1, 1], locationSource: 'OCR', textCheck: 'MATCH', valueCheck: 'MATCH', note: null };

test('a drag works in any direction and stays on the page', () => {
  expect(dragBox([0.5, 0.5], [0.2, 0.3])).toEqual([0.2, 0.3, 0.5, 0.5]);
  expect(dragBox([0.9, 0.9], [1.4, 1.2])).toEqual([0.9, 0.9, 1, 1]);
  expect(dragBox([0.5, 0.5], [0.5, 0.5])).toBeNull();
});
test('cautions appear only when something needs a second look', () => {
  expect(cautions(field)).toEqual([]);
  expect(cautions({ ...field, textCheck: 'MISMATCH', valueCheck: 'MISMATCH', note: 'Overwritten' })).toHaveLength(3);
});
test('dates and rupees are shown the Indian way', () => {
  expect(show('DATE', '2026-03-05')).toBe('05/03/2026');
  expect(show('AMOUNT', '150000')).toBe('₹1,50,000');
  expect(show('TEXT', null)).toBe('Not in this document');
});
test('the newest decision wins', () => {
  const d = (version: number) => ({ fieldId: '1', version, decision: 'CONFIRMED' as const, value: String(version), pageNo: 1, box: null, confirmedBy: '', confirmedAt: '' });
  expect(latest([d(1), d(3), d(2)], '1').version).toBe(3);
});
test('dates show the weekday and never slip a day', () => {
  expect(longDate('2026-05-01')).toBe('Fri 1 May 2026');
  expect(longDate('2026-12-31')).toBe('Thu 31 Dec 2026');
});
test('each way of counting keeps its own steps, in order', () => {
  const s = (checkId: string, readingNo: number, stepNo: number) => ({ checkId, readingNo, stepNo, readingLabel: '', readingOutcome: 'PASS' as const, description: '', resultDate: null, ruleId: null, documentId: null, pageNo: null });
  expect(readings([s('a', 2, 1), s('a', 1, 2), s('b', 1, 1), s('a', 1, 1)], 'a').map(r => r.map(x => x.stepNo))).toEqual([[1, 2], [1]]);
});
test('reviews are counted by outcome', () => {
  expect(tally([{ status: 'verified' }, { status: 'disputed' }, { status: 'unverified' }, { status: 'unverified' }])).toEqual({ verified: 1, disputed: 1, unverified: 2 });
});

test('a point is usable only when every source is found, exact and supports it', () => {
  const c = (x: object) => ({ blocked: true, whole: 'UNCHECKED', settledBy: null, ...x }) as never, k = (ok: boolean) => [{ ok }] as never;
  expect(standing(c({}), k(true))).toEqual({ state: 'waiting', canSettle: false });
  expect(standing(c({ whole: 'NO' }), k(true))).toEqual({ state: 'blocked', canSettle: true });
  expect(standing(c({ whole: 'NO' }), k(false))).toEqual({ state: 'blocked', canSettle: false });
  expect(standing(c({ blocked: false, whole: 'YES' }), k(true)).state).toBe('checked');
  expect(standing(c({ blocked: false, whole: 'YES', settledBy: 'A Judge' }), k(true)).state).toBe('settled');
});

test('the quoted words are marked whatever the spacing, and gaps are honoured', () => {
  const hits = (t: string, q: string) => marked(t, q).filter(x => x.hit).map(x => x.text), law = 'It shall be\npresumed, unless the contrary is proved, that the holder of a cheque received it.';
  expect(hits(law, 'It shall be presumed; unless')).toEqual(['It shall be\npresumed, unless']);
  expect(hits(law, 'shall be presumed [...] the holder of a CHEQUE')).toEqual(['shall be\npresumed', 'the holder of a cheque']);
  expect(hits(law, 'not in there')).toEqual([]);
  expect(marked(law, 'holder').map(x => x.text).join('')).toBe(law);
  expect(hits('यह चेक दिनांक 5 को दिया गया', 'चेक दिनांक')).toEqual(['चेक दिनांक']);
});

test('the desk names the one next step, and only a complete, current draft can be accepted', () => {
  const desk = (x: object) => ({ state: 'OPEN', actions: [], rounds: [{ version: 1 }], cannotRestart: null, waiting: 0, ...x }) as never;
  const view = (x: object) => ({ ready: true, stale: false, issues: [{ id: 'a' }, { id: 'b' }], findings: [{ issueId: 'a' }, { issueId: 'b' }], decision: { outcome: 'CONVICT', stands: true }, ...x }) as never;
  const draft = (x: object | null, current = true) => ({ order: x, current }) as never, text = (...a: Parameters<typeof nextStep>) => nextStep(...a).text;
  expect(text(desk({ rounds: [] }))).toMatch(/not been prepared/);
  expect(nextStep(desk({ waiting: 2 }), view({})).run).toBe(true);
  expect(text(desk({}), view({ findings: [{ issueId: 'a' }] }))).toBe('1 of 2 findings are still to be recorded.');
  expect(text(desk({}), view({ decision: null }))).toMatch(/what the case comes to/);
  expect(text(desk({}), view({ decision: { outcome: 'ACQUIT', stands: false } }))).toMatch(/decided again/);
  expect(text(desk({}), view({}), draft({}))).toMatch(/sentence/);
  expect(nextStep(desk({}), view({}), draft({ passed: {} })).ready).toBe(true);
  expect(nextStep(desk({}), view({}), draft({ passed: {} }, false)).ready).toBe(false);
  expect(nextStep(desk({ state: 'EVIDENCE' }), view({}), draft({ passed: {} })).ready).toBe(false);
  expect(text(desk({ state: 'ACCEPTED', actions: [{ action: 'ACCEPT', judge: 'J', draftVersion: 4 }] }))).toBe('J accepted draft version 4.');
});

test('a sentence reads as one line', () => {
  expect(sentenceText({ months: 1, fine: 400000, compensation: 300000, terms: null, reason: '', judge: '' })).toBe('Sentence: 1 month in jail, a fine of ₹4,00,000, compensation of ₹3,00,000 out of the fine.');
  expect(sentenceText({ months: 0, fine: 0, compensation: 0, terms: 'Until the rising of the court.', reason: '', judge: '' })).toBe('Sentence: Until the rising of the court.');
});
