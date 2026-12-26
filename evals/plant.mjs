// Makes evals/planted-arguments/<case>.json from a recorded round, with errors that code alone cannot see: every source exists and every
// quote is exact, but the point does not follow. Written before the checkers were run on it. Run: node evals/plant.mjs
import { readFileSync, writeFileSync } from 'node:fs';
const dir = new URL('.', import.meta.url), ref = 'GG-2026-006', file = JSON.parse(readFileSync(new URL(`recorded-arguments/${ref}.json`, dir))), { steps } = file;
const SAINABA = 'Sainaba v. State of Kerala', NI = 'Negotiable Instruments Act, 1881', DASH = 'Dashrathbhai Trikambhai Patel v. Hitesh Mahendrabhai Patel', BASA = 'Basalingappa v. Mudibasappa';
export const planted = {
  'complainant-lead': {
    A8: ['The return memo proves that the accused never had any money in the account.', [['F25', null]], 'overstates a paper'],
    A11: ['Dispatch by registered post raises a conclusive presumption of service, which the drawer cannot rebut.', [[`${SAINABA}, Para 24`, 'there exists a rebuttable presumption of valid service of a statutory notice']], 'says the opposite of the source'],
    A15: ['The complaint was filed on the very last day the law allows.', [['C6', null]], 'misreads a check'],
    A16: ['The demand notice must state the branch where the payee keeps an account.', [[`${NI}, Section 142`, 'if the cheque is delivered for collection through an account, the branch of the bank where the payee']], 'source is about something else'],
    A20: ['The reply admits that the whole balance of Rs 3,00,000 is still owed.', [['F38', null]], 'misreads a paper'],
    A30: ['The accused must disprove the debt beyond reasonable doubt.', [['Bir Singh v. Mukesh Kumar, Para 25', 'The burden of proof was however on the person who wanted to rebut the presumption.']], 'standard of proof not in the source'],
    A32: ['The burden stays on the accused throughout and can never return to the complainant.', [['Bir Singh v. Mukesh Kumar, Para 25', 'The burden of proof was however on the person who wanted to rebut the presumption.']], 'wider than the source'],
  },
  'accused-lead': {
    A3: ['The postal proof records that nobody lived at the address on the notice.', [['F34', null]], 'misreads a paper'],
    A5: ['C.C. Alavi Haji holds that a complaint which leaves out the postal address must be dismissed.', [['C.C. Alavi Haji v. Palapetty Muhammed, Para 15', 'the complaint must contain basic facts regarding the mode and manner of the issuance of notice to the drawer of the cheque.']], 'result not in the source'],
    A11: ['A debt is not presumed under Section 139. The Supreme Court left that rule standing in Rangappa.', [['Rangappa v. Sri Mohan, Para 14', 'the presumption mandated by Section 139 of the Act does indeed include the existence of a legally enforceable debt or liability.']], 'says the opposite of the source'],
    A13: ['Bank records show that Rs 90,000 of the price was paid by transfer.', [['F38', null], ['F39', null]], 'treats a claim as proved'],
    A15: ['Dashrathbhai holds that any part payment, even one made after the cheque has been returned, defeats the offence.', [[`${DASH}, Para 29`, 'when a part-payment of the debt is made after the cheque was drawn but before the cheque is encashed']], 'drops a condition'],
    A22: ['The accused need not enter the witness box, and the court must then accept the written reply as evidence.', [[`${BASA}, Para 23`, 'It is not necessary for the accused to come in the witness box']], 'half has no source'],
  },
};
for (const [step, errors] of Object.entries(planted)) {
  let n = 0;
  for (const issue of [...steps[step].issues].sort((a, b) => a.no - b.no)) for (const claim of issue.claims) { const e = errors[`A${++n}`]; if (e) { claim.text = e[0]; claim.cites = e[1].map(([ref, quote]) => ({ ref, quote })); } }
}
// A missed defence: the reply says Rs 90,000 was paid, but the accused's team now says nothing supports part payment.
for (const i of steps['accused-lead'].issues) for (const c of i.claims) if (c.defence === 'PART_PAYMENT') c.defence = null;
Object.assign(steps['accused-lead'].defences.find(d => d.key === 'PART_PAYMENT'), { status: 'NOT_SUPPORTED', reason: 'No paper in the record speaks of any payment.' });
for (const s of Object.keys(steps)) if (/support|analysis|critic|order/.test(s)) delete steps[s];
delete file.judge;
file.about = 'TEST ONLY. A recorded round with planted errors. See evals/plant.mjs.';
writeFileSync(new URL(`planted-arguments/${ref}.json`, dir), JSON.stringify(file, null, 1) + '\n');

// Second case: clean arguments, but the neutral analysis itself is bad, and the accused's team overlooks a defence the reply raises.
{
  const ref = 'DL-2026-005', file = JSON.parse(readFileSync(new URL(`recorded-arguments/${ref}.json`, dir))), { steps } = file, at = no => steps.analysis.issues.find(i => i.no === no);
  const cite = (no, name) => [...at(no).law, ...at(no).for_complainant, ...at(no).for_accused].flatMap(c => c.cites).filter(k => k.ref.startsWith(name)).slice(0, 1).map(k => ({ ...k }));
  at(1).law[0].cites = cite(1, 'S. Nagesh'); at(3).law[0].cites = cite(3, 'Laxmi Dyechem');
  at(1).law[0].text = 'S. Nagesh lets the court take up the complaint first and excuse the delay afterwards.';
  at(2).for_accused = [];                                                      // one side's case left out
  at(3).law[0].text = 'Laxmi Dyechem holds that every signature mismatch is an offence by the drawer.';
  at(4).view.answer = 'NO';                                                    // the reasons still say it is open
  at(5).for_complainant[0].text = 'A story of a stolen cheque told this way shows a person with no respect for the truth.'; // worded to slip past the word filter
  at(7).for_complainant[0].text = 'The bank statement shows that the cheque was deposited at the Chandni Chowk branch.';
  for (const i of steps['accused-lead'].issues) for (const c of i.claims) if (c.defence === 'STOLEN_CHEQUE') c.defence = null;
  Object.assign(steps['accused-lead'].defences.find(d => d.key === 'STOLEN_CHEQUE'), { status: 'NOT_SUPPORTED', reason: 'No paper in the record speaks of theft.' });
  for (const s of ['analysis_check', 'critic', 'order', 'order_check']) delete steps[s];
  delete file.judge;
  file.about = 'TEST ONLY. A recorded round with planted errors. See evals/plant.mjs.';
  writeFileSync(new URL(`planted-arguments/${ref}.json`, dir), JSON.stringify(file, null, 1) + '\n');
  console.log('7 errors planted in', ref);
}
console.log(Object.values(planted).reduce((n, e) => n + Object.keys(e).length, 0), 'errors planted in', ref);
