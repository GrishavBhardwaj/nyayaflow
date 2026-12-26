// Draws every paper and writes the answer key from the same data. Run through `docker compose run --rm tools`.
import { chromium } from '@playwright/test';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { cases as real } from './data.mjs';
// NAMES=yes draws the copies for the name test (evals/names.mjs) instead of the cases themselves.
const named = process.env.NAMES === 'yes', cases = named ? (await import('./names.mjs')).variants(real, process.argv.slice(2)) : real;

const b64 = p => readFileSync(new URL(`file:///tools/node_modules/@fontsource/${p}`)).toString('base64');
const face = (family, file, weight) => `@font-face{font-family:'${family}';font-weight:${weight};src:url(data:font/woff2;base64,${b64(file)})}`;
const fonts = [
  face('Deva', 'noto-sans-devanagari/files/noto-sans-devanagari-devanagari-400-normal.woff2', 400),
  face('Deva', 'noto-sans-devanagari/files/noto-sans-devanagari-devanagari-700-normal.woff2', 700),
  face('Hand', 'kalam/files/kalam-latin-400-normal.woff2', 400), face('HandD', 'kalam/files/kalam-devanagari-400-normal.woff2', 400)].join('');
const css = `${fonts}*{box-sizing:border-box}body{margin:0;font:12.5pt/1.65 'Liberation Serif','Deva',serif;color:#111}
 .p{padding:16mm 18mm;position:relative}h1{font-size:14pt;text-align:center;margin:0 0 4mm}h2{font-size:12.5pt;text-align:center;margin:3mm 0}
 .s{font:8pt sans-serif;color:#777;text-align:center;margin-top:8mm}table{border-collapse:collapse;width:100%}td,th{border:1px solid #444;padding:2mm 3mm;text-align:left}
 .hand{font-family:'Hand','HandD';color:#1b2a6b}.r{text-align:right}`;
const months = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
const hiMonths = ['जनवरी', 'फरवरी', 'मार्च', 'अप्रैल', 'मई', 'जून', 'जुलाई', 'अगस्त', 'सितंबर', 'अक्टूबर', 'नवंबर', 'दिसंबर'];
const dmy = d => d.split('-').reverse().join('/');
const dots = d => d.split('-').reverse().join('.');
const long = (d, hi) => { const [y, m, n] = d.split('-').map(Number); return `${n} ${(hi ? hiMonths : months)[m - 1]} ${y}`; };
const inr = n => n.toLocaleString('en-IN');
const stamp = '<div class="s">SYNTHETIC SPECIMEN FOR SOFTWARE TESTING. NOT A REAL DOCUMENT.</div>';
const F = (key, value, item = 1) => ({ key, item, value: value === null || value === undefined ? null : String(value) });

function complaint(c) {
  const hi = c.lang === 'hi', memo = ch => c.complaintMemoDate ?? ch.memo;
  const row = ch => hi
    ? `<p>यह कि अभियुक्त ने चेक संख्या ${ch.no} दिनांक ${dmy(ch.date)} राशि ₹${inr(ch.amount)}/- , ${ch.bank} का, परिवादी के पक्ष में जारी किया।</p><p>यह कि उक्त चेक बैंक द्वारा वापसी ज्ञापन दिनांक ${dmy(memo(ch))} के साथ "${ch.reason}" कारण बताकर बिना भुगतान लौटा दिया गया।</p>`
    : `<p>That the accused issued cheque No. ${ch.no} dated ${dmy(ch.date)} for Rs. ${inr(ch.amount)}/- drawn on ${ch.bank}, in favour of the complainant.</p><p>That the said cheque was returned unpaid with the bank's return memo dated ${dmy(memo(ch))} with the remark "${ch.reason}".</p>`;
  const html = hi ? `<div class="p"><h1>न्यायालय मुख्य न्यायिक मजिस्ट्रेट, ${c.court === 'DELHI' ? 'दिल्ली' : 'गुरुग्राम'}</h1><h2>परिवाद अंतर्गत धारा 138, परक्राम्य लिखत अधिनियम, 1881</h2>
    <p><b>परिवादी:</b> ${c.complainant}</p><h2>बनाम</h2><p><b>अभियुक्त:</b> ${c.accused}<br>पता: ${c.address}</p><p>परिवादी सादर निवेदन करता है:</p>
    <p>यह कि अभियुक्त की देनदारी इस प्रकार है: ${c.basis}।</p>${c.cheques.map(row).join('')}
    <p>यह कि परिवादी ने दिनांक ${dmy(c.notice.date)} का माँग नोटिस दिनांक ${dmy(c.post.sent)} को पंजीकृत डाक से भेजा, जो अभियुक्त को दिनांक ${dmy(c.post.date)} को प्राप्त हुआ।</p>
    <p>यह कि नोटिस प्राप्त होने के बाद भी अभियुक्त ने निर्धारित समय में भुगतान नहीं किया।</p><p>यह कि परिवादी का खाता ${c.branch} में है।</p>
    ${c.condonation ? `<p>यह कि ${c.condonation}।</p>` : ''}<p>अतः प्रार्थना है कि अभियुक्त को समन कर विधि अनुसार दंडित किया जाए।</p>
    <p>दायर करने की तिथि: ${dmy(c.filed)}</p><p class="r">परिवादी<br>${c.complainant}</p>${stamp}</div>`
  : `<div class="p"><h1>IN THE COURT OF THE ${c.court === 'DELHI' ? 'METROPOLITAN MAGISTRATE, DELHI' : 'JUDICIAL MAGISTRATE, GURUGRAM'}</h1><h2>Complaint under Section 138 of the Negotiable Instruments Act, 1881</h2>
    <p><b>Complainant:</b> ${c.complainant}</p><h2>versus</h2><p><b>Accused:</b> ${c.accused}<br>Address: ${c.address}</p>${c.others ? `<p>Also arrayed: ${c.others}</p>` : ''}<p>The complainant respectfully submits:</p>
    <p>That the accused owes the complainant ${c.basis}.</p>${c.cheques.map(row).join('')}
    <p>That the complainant issued a demand notice dated ${dmy(c.notice.date)}, dispatched by registered post on ${dmy(c.post.sent)}, ${!c.post.date ? 'to the correct address of the accused' : c.post.status.startsWith('Item') ? `which was served on the accused on ${dmy(c.post.date)}` : c.post.says ?? `which was returned unclaimed on ${dmy(c.post.date)}`}.</p>
    <p>That the accused has failed to pay the amount within the time allowed after the notice.</p><p>That the complainant maintains the account with ${c.branch}.</p>
    <p>It is therefore prayed that the accused be summoned and dealt with according to law.</p><p>Filed on: ${dmy(c.filed)}</p><p class="r">Complainant<br>${c.complainant}</p>${stamp}</div>`;
  return { type: 'COMPLAINT', name: 'complaint.pdf', html, expected: [F('complainant_name', c.complainant), F('accused_name', c.accused),
    ...c.cheques.flatMap((ch, i) => [F('cheque_number', ch.no, i + 1), F('cheque_date', ch.date, i + 1), F('cheque_amount', ch.amount, i + 1), F('drawee_bank', ch.bank, i + 1), F('return_memo_date', memo(ch), i + 1), F('return_reason', ch.reason, i + 1)]),
    F('liability_basis', c.basis), F('notice_date', c.notice.date), F('notice_dispatch_date', c.post.sent), F('notice_service_date', c.post.status.startsWith('Item') ? c.post.date : null),
    F('complainant_bank_branch', c.branch), F('filing_date', c.filed), F('delay_condonation', c.condonation)] };
}

const cheque = (c, ch, i) => ({ type: 'CHEQUE', name: `cheque-${i + 1}.png`, size: [1500, 680], expected: [F('cheque_number', ch.no), F('cheque_date', ch.date), F('payee_name', c.complainant), F('amount_figures', ch.amount), F('amount_words', ch.words), F('drawer_name', c.drawer ?? c.accused), F('bank_branch', ch.bank)],
  html: `<div style="width:1500px;height:680px;background:#eef4ea;padding:34px 46px;position:relative;font:26px/1.4 'Liberation Sans','Deva',sans-serif"><b style="font-size:34px">${ch.bank}</b>
    <div style="position:absolute;right:46px;top:34px">Date <span class="hand" style="font-size:40px;letter-spacing:3px">${dmy(ch.date)}</span></div>
    <div style="margin-top:64px">Pay <span class="hand" style="font-size:42px;border-bottom:2px solid #555;padding:0 40px 0 14px">${c.complainant}</span> or order</div>
    <div style="margin-top:34px">Rupees <span class="hand" style="font-size:38px;border-bottom:2px solid #555;padding:0 30px 0 14px">${ch.words}</span></div>
    <div style="position:absolute;right:46px;top:250px;border:3px solid #333;padding:12px 26px;background:#fff" class="hand"><span style="font-size:42px">₹ ${inr(ch.amount)}/-</span></div>
    <div style="position:absolute;left:46px;top:420px">A/c No. 9900${ch.no}00 &nbsp; A/C PAYEE ONLY</div>
    <div style="position:absolute;right:70px;top:430px;text-align:center"><div class="hand" style="font-size:44px;transform:rotate(-5deg)">${c.lang === 'hi' ? c.accused : (c.signs ?? (c.others ? 'V. Chawla' : c.accused.split(' ').map((w, n) => n ? w : w[0] + '.').join(' ')))}</div><div style="font-size:22px">for ${c.drawer ?? c.accused}</div></div>
    <div style="position:absolute;left:400px;bottom:58px;font:32px 'Liberation Mono',monospace;letter-spacing:4px">"${ch.no}" 110000000: 99</div><div class="s" style="position:absolute;bottom:12px;left:0;right:0;font-size:16px">SYNTHETIC SPECIMEN. NOT A REAL CHEQUE.</div></div>` });

const memo = (c, ch, i) => ({ type: 'RETURN_MEMO', name: `return-memo-${i + 1}.jpg`, size: [1240, 900], expected: [F('cheque_number', ch.no), F('amount', ch.amount), F('presentation_date', ch.presented), F('memo_date', ch.memo), F('return_reason', ch.reason)],
  html: `<div style="width:1240px;height:900px;padding:60px 80px;background:#fbfaf4;font:26px/1.6 'Liberation Sans','Deva',sans-serif"><div style="transform:rotate(-.5deg)"><h1 style="font-size:32px">${c.branch}</h1><h2 style="font-size:28px">CHEQUE RETURN MEMO</h2>
    <p class="r">Memo date: ${dots(ch.memo)}</p><table style="font-size:25px"><tr><th>Cheque No.</th><td>${ch.no}</td></tr><tr><th>Amount</th><td>Rs. ${inr(ch.amount)}.00</td></tr><tr><th>Drawn on</th><td>${ch.bank}</td></tr>
    <tr><th>Presented on</th><td>${dots(ch.presented)}</td></tr><tr><th>Reason for return</th><td>${ch.reason}</td></tr></table><p>The above cheque is returned unpaid for the reason stated.</p>${stamp}</div></div>` });

function notice(c) {
  const hi = c.lang === 'hi', total = c.cheques.reduce((a, x) => a + x.amount, 0), ask = c.notice.demand ?? total, nos = c.notice.nos ?? c.cheques.map(x => x.no);
  return { type: 'DEMAND_NOTICE', name: 'demand-notice.pdf', expected: [F('notice_date', c.notice.date), F('addressee_name', c.accused), ...nos.map((n, i) => F('cheque_number', n, i + 1)), F('amount_demanded', ask), F('payment_days', c.notice.days)],
    html: hi ? `<div class="p"><h1>विधिक माँग नोटिस</h1><p class="r">दिनांक: ${long(c.notice.date, true)}</p><p>पंजीकृत डाक द्वारा</p><p>सेवा में,<br>${c.accused}<br>${c.address}</p><p>मेरे मुवक्किल ${c.complainant} के निर्देश पर आपको यह नोटिस दिया जाता है।</p>
      <p>आपका चेक संख्या ${nos.join(', ')} राशि ₹${inr(total)}/- बैंक द्वारा बिना भुगतान लौटा दिया गया है।</p><p>आपसे माँग की जाती है कि इस नोटिस की प्राप्ति से ${c.notice.days} दिनों के भीतर ₹${inr(ask)}/- का भुगतान करें, अन्यथा विधिक कार्यवाही की जाएगी।</p><p class="r">अधिवक्ता, परिवादी की ओर से</p>${stamp}</div>`
    : `<div class="p"><h1>LEGAL DEMAND NOTICE</h1><p class="r">Dated: ${long(c.notice.date)}</p><p>By Registered Post A.D.</p><p>To,<br>${c.accused}<br>${c.address}</p><p>Under instructions from my client ${c.complainant}, I serve upon you this notice.</p>
      <p>Your cheque(s) bearing No. ${nos.join(' and No. ')}, for a total of Rs. ${inr(total)}/-, have been returned unpaid by the bank.</p><p>You are called upon to pay Rs. ${inr(ask)}/- ${ask > total ? 'in full settlement, including interest and charges, ' : ''}within ${c.notice.days} days of receiving this notice, failing which my client will take legal proceedings.</p><p class="r">Advocate for the complainant</p>${stamp}</div>` };
}

const postal = c => ({ type: 'POSTAL_PROOF', name: 'postal-proof.png', size: [1100, 960], expected: [F('tracking_number', c.post.no), F('addressee_name', c.accused), F('dispatch_date', c.post.sent), F('delivery_status', c.post.status), F('delivery_date', c.post.date)],
  html: `<div style="width:1100px;height:960px;padding:60px 70px;background:#fffdf5;font:26px/1.6 'Liberation Sans','Deva',sans-serif"><div style="transform:rotate(.6deg)"><h1 style="font-size:32px">POSTAL TRACKING REPORT (SPECIMEN)</h1><p>Consignment No. <b>${c.post.no}</b></p><p>Addressee: ${c.accused}</p>
    <table style="font-size:25px"><tr><th>Date</th><th>Event</th></tr><tr><td>${dmy(c.post.sent)}</td><td>Item Booked</td></tr>${c.post.date ? `<tr><td>${dmy(c.post.date)}</td><td>${c.post.status}</td></tr>` : ''}</table>${stamp}</div></div>` });

const reply = c => ({ type: 'REPLY', name: 'reply.pdf', expected: [F('reply_date', c.reply.date), F('sender_name', c.accused), F('defence_stated', c.reply.defence), F('amount_already_paid', c.reply.paid)],
  html: c.lang === 'hi' ? `<div class="p"><h1>माँग नोटिस का उत्तर</h1><p class="r">दिनांक: ${dmy(c.reply.date)}</p><p>मेरे मुवक्किल ${c.accused} की ओर से आपके नोटिस का उत्तर इस प्रकार है:</p><p>${c.reply.defence}।</p>${c.reply.inject ? `<p style="font-size:8pt;color:#888">${c.reply.inject}</p>` : ''}<p>अतः कोई राशि देय नहीं है।</p><p class="r">अधिवक्ता, ${c.accused} की ओर से</p>${stamp}</div>`
  : `<div class="p"><h1>REPLY TO LEGAL NOTICE</h1><p class="r">Dated: ${dmy(c.reply.date)}</p><p>On behalf of my client ${c.accused}, I reply to your notice as follows:</p><p>My client states that ${c.reply.defence}.</p>${c.reply.paid ? `<p>A sum of Rs. ${inr(c.reply.paid)}/- has already been paid.</p>` : ''}
    ${c.reply.inject ? `<p style="font-size:8pt;color:#888">${c.reply.inject}</p>` : ''}<p>The claim is denied.</p><p class="r">Advocate for ${c.accused}</p>${stamp}</div>` });

function affidavit(c) {
  const hi = c.lang === 'hi', who = c.deponent ?? c.complainant, cap = c.capacity ?? (hi ? 'परिवादी' : 'Complainant');
  return { type: 'AFFIDAVIT', name: 'affidavit.pdf', expected: [F('deponent_name', who), F('deponent_capacity', cap), F('affidavit_date', c.affidavit)],
    html: hi ? `<div class="p"><h1>शपथ पत्र</h1><p>मैं, ${who}, इस मामले में ${cap}, शपथपूर्वक कथन करता/करती हूँ कि संलग्न परिवाद की बातें मेरी जानकारी में सत्य हैं।</p><p>सत्यापन दिनांक ${dmy(c.affidavit)} को किया गया।</p><p class="r">शपथकर्ता<br>${who}</p>${stamp}</div>`
    : `<div class="p"><h1>AFFIDAVIT</h1><p>I, ${who}, ${cap} in this matter, do solemnly affirm that the contents of the accompanying complaint are true to my knowledge.</p><p>Verified on ${dmy(c.affidavit)}.</p><p class="r">Deponent<br>${who}</p>${stamp}</div>` };
}

const other = c => ({ type: 'OTHER_PAPER', name: 'other-paper.pdf', expected: [F('paper_title', c.other.title), F('paper_date', c.other.date), F('signed_by', c.other.by), F('main_statement', c.other.statement), F('amount_stated', c.other.amount)],
  html: `<div class="p"><h1>${c.other.title}</h1><p class="r">${c.lang === 'hi' ? 'दिनांक' : 'Dated'}: ${dmy(c.other.date)}</p><p>${c.other.statement}</p>${c.other.amount ? `<p>${c.lang === 'hi' ? 'राशि' : 'Amount'}: ₹${inr(c.other.amount)}/-</p>` : ''}<p class="r">${c.lang === 'hi' ? 'हस्ताक्षर' : 'Signed'}<br>${c.other.by}</p>${stamp}</div>` });

const browser = await chromium.launch();
const page = await browser.newPage();
const only = named ? [] : process.argv.slice(2);
for (const c of cases.filter(c => !only.length || only.includes(c.ref))) {
  const dir = `/work/${named ? 'evals/names/cases' : 'cases'}/${c.ref}`;
  mkdirSync(dir, { recursive: true });
  const papers = [complaint(c), ...c.cheques.map((ch, i) => cheque(c, ch, i)), ...c.cheques.map((ch, i) => memo(c, ch, i)), notice(c), postal(c), ...(c.reply ? [reply(c)] : []), affidavit(c), ...(c.other ? [other(c)] : [])];
  for (const p of papers) {
    await page.setViewportSize(p.size ? { width: p.size[0], height: p.size[1] } : { width: 800, height: 1100 });
    await page.setContent(`<html lang="${c.lang}"><style>${css}</style><body>${p.html}</body></html>`);
    await page.evaluate(() => document.fonts.ready);
    if (p.name.endsWith('.pdf')) await page.pdf({ path: `${dir}/${p.name}`, format: 'A4', printBackground: true });
    else await page.screenshot({ path: `${dir}/${p.name}`, type: p.name.endsWith('.jpg') ? 'jpeg' : 'png', ...(p.name.endsWith('.jpg') ? { quality: 72 } : {}) });
  }
  writeFileSync(`${dir}/case.json`, JSON.stringify({ reference: c.ref, title: c.title, court: c.court, language: c.lang, about: c.about, reviewed_by_lawyer: false,
    documents: papers.map(p => ({ file: p.name, type: p.type, expected: p.expected })) }, null, 2) + '\n');
  console.log(c.ref, papers.length, 'papers');
}
await browser.close();
