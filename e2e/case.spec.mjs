// One full case per language: prepare, replay recorded AI answers, confirm every field in the browser. No AI is used.
import { copyFileSync, existsSync, readFileSync, readdirSync } from 'node:fs';
import { expect, test } from '@playwright/test';
import { replay as replaySteps, recorded } from './replay-arguments.mjs';

const jobs = '/work/jobs-test';
async function signIn(page, name) {
  await page.goto('/');
  await page.getByLabel('User name').fill(name);
  await page.getByLabel('Password').fill(process.env.DEMO_PASSWORD);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('heading', { name: 'Cases' })).toBeVisible();
}
function replay(ref) {
  const { documents } = JSON.parse(readFileSync(`/work/cases/${ref}/case.json`));
  for (const d of documents) {
    const folder = readdirSync(`${jobs}/${ref}`).find(f => f.replace(/-[0-9a-f]{8}$/, '') === d.type.toLowerCase().replace('_', '-'));
    expect(existsSync(`${jobs}/${ref}/${folder}/job.json`)).toBe(true);
    copyFileSync(`/work/evals/recorded/${ref}/${d.file}.json`, `${jobs}/${ref}/${folder}/answer.json`);
  }
  return documents.length;
}

for (const ref of ['GG-2026-002', 'DL-2026-001']) test(`${ref} goes from upload to confirmed fields`, async ({ page }) => {
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await signIn(page, 'clerk');
  await page.getByRole('link', { name: ref }).click();
  await expect(page.getByRole('heading', { name: 'Add a paper' })).toBeVisible(); // the case page itself, not the list before it
  await expect(page.getByText('Reading text…')).toHaveCount(0, { timeout: 60_000 });
  await page.getByRole('button', { name: /Prepare AI reading/ }).click({ timeout: 60_000 });
  await expect(page.getByText(`/run-case ${ref}`)).toBeVisible();
  const papers = replay(ref);
  await expect(page.getByText(/Needs confirming/)).toHaveCount(papers, { timeout: 40_000 });

  for (let i = 0; i < papers; i++) {
    await page.locator('.rows a', { hasText: 'Needs confirming' }).first().click();
    await expect(page.getByText('AI-assisted draft. Not a judgment.')).toBeVisible();
    const fields = page.locator('.field'), total = await fields.count(), isCheque = await page.getByRole('heading', { name: 'Cheque', exact: true }).isVisible();
    expect(await page.getByRole('button', { name: /all/i }).count()).toBe(0); // no bulk accept
    for (let n = 0; n < total; n++) {
      const open = page.locator('.field.active');
      const confirm = open.getByRole('button', { name: /^(Confirm|Save correction)$/ });
      if (isCheque && n === 0) {           // correct one value and mark its place by hand
        await expect(page.locator('.mark')).toBeVisible();
        await expect(page.locator('.sheet img')).toHaveJSProperty('complete', true);
        await open.getByRole('button', { name: 'Mark again' }).click();
        const s = await page.locator('.sheet').boundingBox();
        await page.mouse.move(s.x + s.width * .3, s.y + s.height * .5);
        await page.mouse.down(); await page.mouse.move(s.x + s.width * .5, s.y + s.height * .6, { steps: 4 }); await page.mouse.up();
        await open.getByLabel('Value').fill('999999');
        await expect(confirm).toHaveText('Save correction');
      }
      if (await confirm.isEnabled()) await confirm.click(); else await open.getByRole('button', { name: 'Not in this document', exact: true }).click();
      await expect(page.getByText(`${n + 1} of ${total} decided`)).toBeVisible();
    }
    if (isCheque) await expect(fields.first()).toContainText('Corrected');
    await page.getByRole('link', { name: `Back to ${ref}` }).click();
  }
  await expect(page.locator('.status.CONFIRMED')).toHaveCount(papers);
  await page.getByRole('link', { name: 'Checklist' }).click();
  await page.getByRole('button', { name: 'Run checks' }).click();
  await expect(page.locator('.check-row', { hasText: 'Papers agree with each other' })).toContainText('Needs a person'); // the cheque number was changed above
  await expect(page.locator('.check-row', { hasText: 'Complaint not filed late' })).toContainText('Met');
  expect(errors).toEqual([]);
});

test('the judge can look but not decide, and only the admin sees the audit log', async ({ browser }) => {
  const judge = await (await browser.newContext({ baseURL: process.env.APP_URL })).newPage();
  await signIn(judge, 'judge');
  await expect(judge.getByRole('button', { name: 'New case' })).toHaveCount(0);
  await judge.goto('/#/audit');
  await expect(judge.getByText('Your role does not allow this.')).toBeVisible();
  const admin = await (await browser.newContext({ baseURL: process.env.APP_URL })).newPage();
  await signIn(admin, 'admin');
  await admin.getByRole('link', { name: 'Audit log' }).click();
  await expect(admin.getByText('Every entry is intact.')).toBeVisible();
});

test('pages fit a phone screen', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 812 });
  await signIn(page, 'clerk');
  await page.getByRole('button', { name: 'Increase text size' }).click(); // the hardest case for a narrow screen
  for (const hash of ['#/', '#/cases/GG-2026-002']) {
    await page.goto('/' + hash);
    await page.waitForLoadState('networkidle');
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
  }
});

test('the checklist shows every way of counting, and works for a judge on a phone', async ({ page }) => {
  await signIn(page, 'judge');
  await page.goto('/#/cases/DL-2026-009/checks');
  await expect(page.getByText('AI-assisted draft. Not a judgment.')).toBeVisible();
  await expect(page.getByText(/unverified. A lawyer has not checked/)).toBeVisible();
  const late = page.locator('.check-row', { hasText: 'Complaint not filed late' });
  await expect(late.locator('summary .outcome').first()).toHaveText('Needs a person');
  await late.locator('summary').first().click();
  await expect(late.getByRole('heading', { name: /Closed last day does not move Not met/ })).toBeVisible();
  await expect(late.getByRole('heading', { name: /Closed last day moves Met/ })).toBeVisible();
  await expect(late.getByText('The court was closed on the last day: Budha Purnima.').first()).toBeVisible();
  await expect(late.getByText('Sat 2 May 2026').first()).toBeVisible();
  await expect(page.getByRole('row', { name: /before the trial court's judgment/ })).toContainText('₹10,500 (5%)');
  await page.setViewportSize({ width: 375, height: 812 });
  for (const hash of ['#/cases/DL-2026-009/checks', '#/law/rules', '#/law/holidays', '#/law/sources', '#/law/search/section%20138', '#/law/citations']) {
    await page.goto('/' + hash);
    await page.waitForLoadState('networkidle');
    await page.evaluate(() => document.querySelectorAll('details').forEach(d => { d.open = true; }));
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
  }
  await page.goto('/#/cases/GG-2026-010/checks'); // same dates, other court
  await expect(page.locator('.check-row', { hasText: 'Complaint not filed late' }).locator('summary .outcome').first()).toHaveText('Not met');
});

test('a judge finds law in both languages, and fake citations are blocked', async ({ page }) => {
  await signIn(page, 'judge');
  await page.getByRole('link', { name: 'Law library' }).click();
  await expect(page.getByRole('heading', { name: 'Law library' })).toBeVisible(); // the case list has a search box too
  await page.getByRole('searchbox').fill('section 143A');
  await page.getByRole('button', { name: 'Search' }).click();
  await expect(page.locator('.hit').first()).toContainText('Negotiable Instruments Act, 1881, Section 143A');
  await page.getByRole('searchbox').fill('खाता बंद होने के कारण चेक वापस');
  await page.getByRole('button', { name: 'Search' }).click();
  await expect(page.locator('.hit', { hasText: 'Laxmi Dyechem' }).first()).toBeVisible();
  await page.locator('.hit', { hasText: 'Laxmi Dyechem' }).first().click();
  await expect(page.locator('.passage')).toContainText(/account/);
  await page.goto('/#/law/citations');
  await page.getByLabel(/Paste any legal text/).fill('Under section 139 of the NI Act and Ramesh Traders v. Suresh Kumar, (2018) 7 SCC 412, the burden shifts. Rangappa v. Sri Mohan, (2010) 11 SCC 441, para 14 says “the accused must prove innocence beyond all doubt”.');
  await page.getByRole('button', { name: 'Check', exact: true }).click();
  await expect(page.getByText('At least one citation or quotation is blocked.')).toBeVisible();
  await expect(page.locator('.hit', { hasText: 'Section 139' }).locator('.verdict')).toHaveText('Found');
  await expect(page.locator('.hit', { hasText: 'Ramesh Traders' }).locator('.verdict')).toHaveText('Blocked');
  await expect(page.locator('.hit', { hasText: 'para 14' }).locator('.verdict')).toHaveText('Found');
  await expect(page.locator('.hit', { hasText: 'beyond all doubt' }).locator('.verdict')).toHaveText('Blocked');
  await page.goto('/#/law/rules');
  await page.locator('.law summary').first().click();
  await expect(page.getByRole('button', { name: 'Confirm against source' })).toHaveCount(0); // a judge can read, not verify
  await page.goto('/#/cases/DL-2026-009/checks');
  await page.getByText(/Procedure law:.*BNSS/).click();
  await page.getByText('Old and new section numbers').click();
  await expect(page.getByRole('row', { name: 'Summary trial 262 285' })).toBeVisible();
});

test('a lawyer confirms one rule and reports a problem with another', async ({ page, browser }) => {
  await signIn(page, 'lawyer');
  await page.goto('/#/law/rules');
  expect(await page.getByRole('button', { name: /all/i }).count()).toBe(0); // no bulk confirming
  const rule = page.locator('.law', { hasText: 'Thirty days to send the demand notice' });
  await rule.locator('summary').click();
  await expect(rule.locator('blockquote')).toContainText('within thirty days');
  await rule.getByRole('button', { name: 'Confirm against source' }).click();
  await expect(rule.locator('.tagged')).toHaveText('Verified');
  await expect(page.locator('.tally')).toContainText('1 of');
  const other = page.locator('.law', { hasText: 'A closed last day may move' });
  await other.locator('summary').click();
  await other.getByRole('button', { name: 'Report a problem' }).click();
  await expect(other.getByRole('button', { name: 'Report problem', exact: true })).toBeDisabled();
  await other.getByLabel('What is wrong?').fill('Needs a High Court ruling');
  await other.getByRole('button', { name: 'Report problem', exact: true }).click();
  await expect(other.locator('.tagged')).toHaveText('Problem reported');
  const judge = await (await browser.newContext({ baseURL: process.env.APP_URL })).newPage();
  await signIn(judge, 'judge');
  await judge.goto('/#/cases/DL-2026-009/checks');
  await expect(judge.getByText(/A lawyer has reported a problem with a rule used here: A closed last day/)).toBeVisible();
});

test.describe.serial('one case, read and then sent back', () => {
test('both sides argue every issue, every defence is dealt with, and it reads on a phone', async ({ page }) => {
  await signIn(page, 'judge');
  await page.goto('/#/cases/GG-2026-006');
  await page.getByRole('link', { name: 'Case desk' }).click();
  await page.locator('.tabs').getByRole('link', { name: 'Arguments' }).click();
  await expect(page.getByText('AI-assisted draft. Not a judgment.')).toBeVisible();
  await expect(page.getByText(/These are not findings/)).toBeVisible();
  const issues = page.locator('.issue'), n = await issues.count();
  expect(n).toBeGreaterThan(3);
  await expect(page.locator('.team')).toHaveCount(n * 2);
  await expect(page.getByRole('heading', { name: 'Rebuttal' }).first()).toBeVisible();
  const rows = page.locator('section', { hasText: 'The seven common defences' }).last().locator('tbody tr');
  await expect(rows).toHaveCount(7);
  for (const row of await rows.all()) await expect(row).toContainText(/Argued\.|Not supported on this record\./);
  await expect(rows.filter({ hasText: 'Part of the money was already paid' })).toContainText('Argued.');
  expect(await page.getByRole('button', { name: /agree|\ball\b/i }).count()).toBe(0); // the judge's findings come later, one at a time
  await page.getByText('How the teams were kept apart').click();
  for (const step of ['Accused: Research', 'Accused: First draft', 'Accused: Final argument']) await expect(page.getByRole('row', { name: new RegExp('^' + step) }).locator('td').nth(1)).not.toContainText('Complainant');
  await expect(page.getByRole('row', { name: /^Accused: Rebuttal/ }).locator('td').nth(1)).toContainText('Complainant: Final argument');
  await expect(page.locator('.team', { has: page.getByRole('heading', { name: 'Complainant', exact: true }) }).getByText(/Raises the defence/)).toHaveCount(0);
  await expect(page.locator('.team', { has: page.getByRole('heading', { name: 'Accused', exact: true }) }).getByText(/Raises the defence/).first()).toBeVisible();
  await page.locator('.claims summary').first().click();
  await expect(page.locator('.cites').first()).toBeVisible();
  await page.setViewportSize({ width: 375, height: 812 });
  await page.evaluate(() => document.querySelectorAll('details').forEach(d => { d.open = true; }));
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
});

  test('the judge can ask for evidence, reopen, and ask for a fresh evaluation, and the old round stays', async ({ page }) => {
    await signIn(page, 'judge');
    await page.goto('/#/cases/GG-2026-006/summary');
    await expect(page.getByText('7 of 7 findings are still to be recorded.')).toBeVisible();
    await page.getByRole('button', { name: 'Ask for more evidence' }).click();
    await expect(page.getByRole('button', { name: 'Ask for it' })).toBeDisabled();
    await page.getByText('Add an open question from the analysis').click();
    await page.locator('.add button').first().click();
    await page.getByRole('button', { name: 'Ask for it' }).click();
    await expect(page.locator('.state')).toHaveText('Waiting for evidence');
    await page.getByRole('link', { name: 'Issues', exact: true }).click();
    await expect(page.locator('.issue').first()).toBeVisible();
    await expect(page.getByRole('button', { name: 'Record finding' })).toHaveCount(0);
    await page.getByRole('button', { name: 'Reopen the case' }).click();
    await page.getByLabel('Why is it reopened?').fill('The bank statement was read.');
    await page.getByRole('button', { name: 'Reopen', exact: true }).click();
    await expect(page.locator('.state')).toHaveText('Open');
    await page.getByRole('button', { name: 'Ask for a fresh evaluation' }).click();
    await page.getByLabel('What should they look at?').fill('Look closely at the address on the notice.');
    await page.getByRole('button', { name: 'Start the fresh evaluation' }).click();
    await expect(page.getByText('/run-case GG-2026-006')).toBeVisible();
    await expect(page.locator('.left')).toContainText('Look closely at the address on the notice.');
    await page.getByLabel('Round').selectOption('1');
    await expect(page.getByText(/This is an older round/)).toBeVisible();
    await expect(page.locator('.issue')).toHaveCount(7);
    await page.getByRole('link', { name: 'Full trace' }).click();
    await expect(page.locator('.log').first()).toContainText('Asked for a fresh evaluation');
    await page.locator('.runs summary', { hasText: 'Neutral analysis (round 1)' }).click();
    await expect(page.locator('.runs pre').first()).toContainText('Your job: neutral analysis');
    await page.setViewportSize({ width: 375, height: 812 });
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
  });
});

/** A whole case in the judge's hands, from the first finding to an accepted draft, using recorded AI drafts. */
for (const [ref, name, size] of [['GG-2026-004', 'a laptop', { width: 1366, height: 768 }], ['DL-2026-005', 'a phone', { width: 375, height: 812 }]]) test(`the judge takes ${ref} from findings to an accepted draft on ${name}`, async ({ page }) => {
  test.setTimeout(150_000);
  await page.setViewportSize(size);
  const errors = [], phone = size.width < 900, { judge } = recorded(ref), tab = async n => { await page.locator('.tabs').getByRole('link', { name: n, exact: true }).click(); }, blanks = page.locator('.blank');
  page.on('pageerror', e => errors.push(e.message));
  const fits = async () => expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(size.width);
  await signIn(page, 'judge');
  await page.goto(`/#/cases/${ref}/summary`);
  await expect(page.getByText('AI-assisted draft. Not a judgment.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Accept the draft' })).toBeDisabled();
  await fits();

  // A source opens beside the text, at its place on the paper.
  await page.locator('.left table a').nth(1).click();
  await expect(page.locator('.papers .caption')).toContainText('Cheque date');
  await expect(page.locator('.papers .mark')).toBeInViewport();
  await expect(page).toHaveURL(/summary$/);
  await fits();
  if (phone) await page.getByRole('button', { name: 'Close' }).click();
  await tab('Issues');
  const issues = page.locator('.issue'), n = judge.findings.length;
  await expect(issues).toHaveCount(n);
  await issues.first().locator('.claims summary').first().click();
  await issues.first().locator('.cites a[href*="/law/"]').first().evaluate(a => { a.closest('details').open = true; a.click(); });
  await expect(page.locator('.papers mark').first()).toBeInViewport();
  if (phone) await page.getByRole('button', { name: 'Close' }).click();

  // One finding at a time. None shows in the draft until all are recorded.
  expect(await page.getByRole('button', { name: /\ball\b/i }).count()).toBe(0);
  const words = { YES: 'Yes', NO: 'No', OPEN: 'Cannot be decided on this record' }, say = { AGREE: 'I agree', DISAGREE: 'I disagree', EDIT: 'Edit it' };
  for (const f of judge.findings) {
    const issue = issues.nth(f.no - 1);
    await issue.getByRole('button', { name: 'Record finding' }).click();
    await expect(issue.getByRole('button', { name: 'Save this finding' })).toBeDisabled();
    await issue.getByLabel(say[f.response]).check();
    if (f.response !== 'AGREE') { await issue.getByLabel(words[f.answer], { exact: true }).check(); await issue.getByLabel('Your finding').fill(f.finding); }
    await issue.getByLabel('Your reason').fill(f.reason);
    await issue.getByRole('button', { name: 'Save this finding' }).click();
    await expect(issue.getByRole('button', { name: 'Change finding' })).toBeVisible();
    if (f.no === 1) { await tab('Draft order'); await expect(blanks).toHaveCount(n + 1); await fits(); await tab('Issues'); }
  }
  await expect(page.getByText('Now decide what the case comes to.')).toBeVisible();
  await page.getByLabel(judge.decision.outcome === 'CONVICT' ? 'Convict the accused' : 'Let the case go on').check();
  await page.getByLabel('Your reason').fill(judge.decision.reason);
  await page.getByRole('button', { name: 'Save and prepare the draft order' }).click();
  await expect(page.getByText(`/run-case ${ref}`)).toBeVisible();
  await replaySteps(ref, true);

  if (judge.decision.outcome === 'CONVICT') {
    await expect(page.getByText('The sentence is still to be recorded.')).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('button', { name: 'Accept the draft' })).toBeDisabled();
    await tab('Draft order');
    await expect(page.getByText('No jail term is offered. The largest fine is ₹14,00,100.')).toBeVisible();
    await page.getByRole('button', { name: 'Copy into the sentence' }).first().click();
    await page.getByLabel('Jail, in months').fill('3');
    await page.getByLabel('Your reason').fill('It covers both cheques.');
    await page.getByRole('button', { name: 'Record the sentence' }).click();
    await expect(page.getByText("A company can't be sent to jail.")).toBeVisible();
    await page.getByLabel('Jail, in months').fill('0');
    await page.getByRole('button', { name: 'Record the sentence' }).click();
    await expect(page.getByText('Sentence: a fine of ₹7,00,050, compensation of ₹7,00,050 out of the fine.').first()).toBeVisible();
  } else await tab('Draft order');
  await expect(page.getByRole('button', { name: 'Accept the draft' })).toBeEnabled({ timeout: 20_000 });
  await expect(blanks).toHaveCount(0);
  await page.evaluate(() => document.querySelectorAll('.order details').forEach(d => { d.open = true; }));
  await fits();

  await page.getByRole('button', { name: 'Accept the draft' }).click();
  await expect(page.getByRole('button', { name: 'Accept this version' })).toBeDisabled();
  await page.getByLabel(/I have read version/).check();
  await page.getByRole('button', { name: 'Accept this version' }).click();
  await expect(page.locator('.state')).toHaveText('Draft accepted');
  await expect(page.getByRole('button', { name: /Record the sentence|Replace the sentence/ })).toHaveCount(0);
  await tab('Issues');
  await expect(issues).toHaveCount(n);
  await expect(page.getByRole('button', { name: 'Change finding' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Reopen the case' }).click();
  await page.getByLabel('Why is it reopened?').fill('To correct one finding.');
  await page.getByRole('button', { name: 'Reopen', exact: true }).click();
  await expect(page.locator('.state')).toHaveText('Open');
  await tab('Draft order');
  await page.getByLabel('Version').selectOption('1');
  await expect(page.getByText(/This version is out of date/)).toBeVisible();
  await expect(blanks).toHaveCount(n + 1);
  await tab('Full trace');
  for (const s of ['Accepted draft version', 'Reopened the case']) await expect(page.locator('.log').first()).toContainText(s);
  await fits();
  expect(errors).toEqual([]);
});

test('others can read the desk but not act on it', async ({ page }) => {
  await signIn(page, 'clerk');
  await page.goto('/#/cases/DL-2026-009/summary');
  await expect(page.getByText('The arguments have not been prepared yet.')).toBeVisible();
  await expect(page.getByRole('region', { name: 'Case actions' })).toHaveCount(0);
});
