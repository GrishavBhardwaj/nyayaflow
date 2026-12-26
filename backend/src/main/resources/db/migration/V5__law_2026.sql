-- Rules and court calendars read on 23 December 2026. Every row is unverified until a lawyer confirms it.
-- To change the law, add a new migration with version 2 of the rule and close version 1 with effective_to. Never edit this file.
CREATE FUNCTION pg_temp.src(k text, t text, c text, u text, h text) RETURNS uuid LANGUAGE sql AS $$
  INSERT INTO legal_source (kind, title, citation, url, retrieved_on, sha256, sha256_of) VALUES (k, t, c, u, '2026-12-23', coalesce(h, ''), CASE WHEN h IS NULL THEN 'PASSAGES' ELSE 'FILE' END) RETURNING id $$;
CREATE FUNCTION pg_temp.psg(s uuid, l text, t text) RETURNS uuid LANGUAGE sql AS $$
  INSERT INTO source_passage (source_id, locator, text) VALUES (s, l, t) RETURNING id $$;
CREATE FUNCTION pg_temp.rule(k text, t text, v jsonb, f date, p uuid, n text DEFAULT NULL) RETURNS void LANGUAGE sql AS $$
  INSERT INTO legal_rule (rule_key, title, version, value, effective_from, passage_id, note) VALUES (k, t, 1, v, f, p, n) $$;

DO $law$
DECLARE s uuid; p uuid; econ uuid; ni constant date := '2015-12-26';
  ni_note constant text := 'Effective date shown is the date of the version read, not the date the words first applied. Compare with the official Gazette text.';
BEGIN
  -- ---- the Act ----
  s := pg_temp.src('STATUTE', 'Negotiable Instruments Act, 1881', 'Act 26 of 1881, as amended to 26 December 2015', 'https://indiankanoon.org/doc/1132672/', NULL);
  p := pg_temp.psg(s, 'Section 138, proviso (a)', 'the cheque has been presented to the bank within a period of six months from the date on which it is drawn or within the period of its validity, whichever is earlier;');
  PERFORM pg_temp.rule('presentation_months', 'Six months to present the cheque', '{"months":6}', ni, p, ni_note);
  p := pg_temp.psg(s, 'Section 138, proviso (b)', 'the payee or the holder in due course of the cheque, as the case may be, makes a demand for the payment of the said amount of money by giving a notice in writing, to the drawer of the cheque, within thirty days of the receipt of information by him from the bank regarding the return of the cheque as unpaid;');
  PERFORM pg_temp.rule('notice_days', 'Thirty days to send the demand notice', '{"days":30}', ni, p, ni_note || ' Same words quoted in 2026 INSC 1069, para 18. The Delhi Government web copy still shows the older fifteen days.');
  p := pg_temp.psg(s, 'Section 138, proviso (c)', 'the drawer of such cheque fails to make the payment of the said amount of money to the payee or, as the case may be, to the holder in due course of the cheque, within fifteen days of the receipt of the said notice.');
  PERFORM pg_temp.rule('payment_days', 'Fifteen days to pay after receiving the notice', '{"days":15}', ni, p, ni_note);
  p := pg_temp.psg(s, 'Section 138, opening words', 'returned by the bank unpaid, either because of the amount of money standing to the credit of that account is insufficient to honour the cheque or that it exceeds the amount arranged to be paid from that account by an agreement made with that bank');
  PERFORM pg_temp.rule('return_reasons', 'Reasons for return named in the section', '{"named":["insufficient","exceeds"]}', ni, p, ni_note);
  p := pg_temp.psg(s, 'Section 141(1)', 'If the person committing an offence under section 138 is a company, every person who, at the time the offence was committed, was in charge of, and was responsible to the company for the conduct of the business of the company, as well as the company, shall be deemed to be guilty of the offence');
  PERFORM pg_temp.rule('company', 'Who answers for a company', '{}', ni, p, ni_note);
  p := pg_temp.psg(s, 'Section 142(2)(a) and Explanation', 'if the cheque is delivered for collection through an account, the branch of the bank where the payee or holder in due course, as the case may be, maintains the account, is situated; [...] where a cheque is delivered for collection at any branch of the bank of the payee or holder in due course, then, the cheque shall be deemed to have been delivered to the branch of the bank in which the payee or holder in due course, as the case may be, maintains the account.');
  PERFORM pg_temp.rule('jurisdiction', 'The court for the payee''s own bank branch', '{}', ni, p, ni_note);
  p := pg_temp.psg(s, 'Section 147', 'Notwithstanding anything contained in the Code of Criminal Procedure, 1973 (2 of 1974), every offence punishable under this Act shall be compoundable.');
  PERFORM pg_temp.rule('compoundable', 'The offence can be settled', '{}', ni, p, ni_note);

  s := pg_temp.src('JUDGMENT', 'S. Nagesh v. Shobha S. Aradhya', '2026 INSC 27', 'https://api.sci.gov.in/supremecourt/2024/52108/52108_2024_12_1503_67226_Judgement_06-Jan-2026.pdf', 'aca52f954d8533118f7bfa1777279dc18de2c386bd5af341234b6d31ad514748');
  p := pg_temp.psg(s, 'Para 13, quoting section 142(1)(b)', 'such complaint is made within one month of the date on which the cause of action arises under clause (c) of the proviso to Section 138: Provided that the cognizance of a complaint may be taken by the Court after the prescribed period, if the complainant satisfies the Court that he had sufficient cause for not making a complaint within such period.');
  PERFORM pg_temp.rule('complaint_months', 'One month to file the complaint', '{"months":1}', '2003-02-06', p, 'Para 13 gives 6 February 2003 as the start of the proviso, added by Act 55 of 2002.');
  p := pg_temp.psg(s, 'Para 14', 'The satisfaction in that regard, resulting in condonation of the delay, must therefore precede the act of taking cognizance.');
  PERFORM pg_temp.rule('late_complaint', 'Delay must be excused before the court takes up the complaint', '{}', '2003-02-06', p);

  s := pg_temp.src('RULES', 'RBI circular: Payment of Cheques/Drafts/Pay Orders/Banker''s Cheques', 'DBOD.AML BC.No.47/14.01.001/2011-12, 4 November 2011', 'https://rbi.org.in/scripts/NotificationUser.aspx?Id=6805', NULL);
  p := pg_temp.psg(s, 'Direction', 'if they are presented beyond the period of three months from the date of such instrument.');
  PERFORM pg_temp.rule('validity_months', 'Banks stop paying a cheque after three months', '{"months":3}', '2012-04-01', p, 'This is the usual validity. A cheque can be printed with a shorter one.');

  -- ---- counting time ----
  s := pg_temp.src('STATUTE', 'General Clauses Act, 1897', 'Act 10 of 1897', 'https://www.latestlaws.com/mobile/app/bare-acts/187', NULL);
  p := pg_temp.psg(s, 'Section 9(1)', 'it shall be sufficient, for the purpose of excluding the first in a series of days or any other period of time, to use the word from, and, for the purpose of including the last in a series of days or any other period of time, to use the word to.');
  PERFORM pg_temp.rule('first_day', 'The first day is not counted, the last day is', '{}', '1897-03-11', p, 'Applied to section 138 periods in Econ Antri.');
  p := pg_temp.psg(s, 'Section 3(35)', 'month shall mean a month reckoned according to the British calendar;');
  PERFORM pg_temp.rule('month', 'A month is a calendar month, not thirty days', '{}', '1897-03-11', p);
  p := pg_temp.psg(s, 'Section 10(1)', 'if the Court or office is closed on that day or the last day of the prescribed period, the act or proceeding shall be considered as done or taken in due time if it is done or taken on the next day afterwards on which the Court or office is open: Provided that nothing in this section shall apply to any act or proceeding to which the [Indian Limitation Act, 1877] applies.');
  PERFORM pg_temp.rule('closed_last_day', 'A closed last day may move to the next open day', '{}', '1897-03-11', p,
    'Not settled for section 138, so it is always shown as a second reading. Section 10(2) covers Central Acts made on or after 14 January 1887, and this Act is from 1881. High Courts are reported to differ on notices. No Supreme Court ruling on the point was found.');

  econ := pg_temp.src('JUDGMENT', 'Econ Antri Ltd v. Rom Industries Ltd', 'Criminal Appeal No. 1079 of 2006, 26 August 2013', 'https://api.sci.gov.in/jonew/judis/40692.pdf', '552dce500f0620bd59f83b33d754022892767e6f36d28968b7f937f55b631bbc');
  p := pg_temp.psg(econ, 'Para 25', 'We hold that for the purpose of calculating the period of one month, which is prescribed under Section 142(b) of the N.I. Act, the period has to be reckoned by excluding the date on which the cause of action arose.');
  PERFORM pg_temp.rule('month_from_cause', 'The day the cause of action arises is not counted', '{}', '2013-08-26', p);
  p := pg_temp.psg(econ, 'Para 5, on Saketh India', 'within 15 days of the receipt of the notice i.e. on or before 14/10/1995. The accused failed to pay the amount. The cause of action, therefore, arose on 15/10/1995. [...] The complaint filed on 15/11/1995 was, therefore, within time.');
  PERFORM pg_temp.rule('month_corresponding', 'A month ends on the same date of the next month', '{}', '2013-08-26', p, 'The quoted sentence on 15/11/1995 states the complainant''s case, which Saketh accepted and para 25 confirms.');
  s := pg_temp.src('JUDGMENT', 'Rameshchandra Ambalal Joshi v. State of Gujarat', 'Criminal Appeal No. 434 of 2014, 18 February 2014', 'https://www.advocatekhoj.com/library/judgments/announcement.php?WID=4502', NULL);
  p := pg_temp.psg(s, 'On six months from the cheque date', 'In this case, six months'' period expired a day prior to the corresponding month. In the case in hand, no such day falls in the corresponding month and therefore the last day would be last date of the immediate previous month.');
  PERFORM pg_temp.rule('month_day_before', 'A month may end one day earlier', '{}', '2014-02-18', p, 'Shown as a second reading for presenting the cheque only.');

  -- ---- service, early complaints, the demand, part payment ----
  s := pg_temp.src('JUDGMENT', 'Sainaba v. State of Kerala', '2026 INSC 1069', 'https://api.sci.gov.in/supremecourt/2025/61269/61269_2025_8_1501_74784_Judgement_30-Sep-2026.pdf', 'ba47cdb285b4bf996f12cf690d796d43381fef401f8f41d741c50fab3fa51974');
  p := pg_temp.psg(s, 'Para 20, quoting K. Bhaskaran para 25', 'when a notice is returned by the sendee as unclaimed such date would be the commencing date in reckoning the period of 15 days contemplated in clause (c) to the proviso of Section 138 of the Act.');
  PERFORM pg_temp.rule('unclaimed_date', 'An unclaimed notice counts from the day it was returned', '{}', '1999-01-01', p, 'The drawer may still prove they never knew of it. K. Bhaskaran is reported at (1999) 7 SCC 510; its exact date was not read.');
  p := pg_temp.psg(s, 'Para 19, quoting section 27 of the General Clauses Act', 'the service shall be deemed to be effected by properly addressing, pre-paying and posting by registered post, a letter containing the document, and, unless the contrary is proved, to have been effected at the time at which the letter would be delivered in the ordinary course of post.');
  PERFORM pg_temp.rule('ordinary_post', 'A posted notice counts from when post would normally arrive', '{}', '1897-03-11', p, 'The law fixes no number of days, so the engine tests the earliest possible day, the day of posting.');
  s := pg_temp.src('JUDGMENT', 'Yogendra Pratap Singh v. Savitri Pandey', '[2014] 12 S.C.R., Criminal Appeal No. 605 of 2012, 19 September 2014', 'https://hcraj.nic.in/sci/2012/4-605-2012_2014-09-19.pdf', '3efbb4935ebcf38d7273d99b7869529c843a62bcc25c35b51d1ec065a2dcc813');
  p := pg_temp.psg(s, 'Para 39', 'no complaint can be maintained against the drawer of the cheque before the expiry of 15 days from the date of receipt of notice because the drawer/accused cannot be said to have committed any offence until then.');
  PERFORM pg_temp.rule('early_complaint', 'A complaint filed before the time to pay ends cannot stand', '{}', '2014-09-19', p, 'Para 42 lets the payee file a fresh complaint and ask for the delay to be excused.');
  s := pg_temp.src('JUDGMENT', 'Kaveri Plastics v. Mahdoom Bawa Bahrudeen Noorul', '2025 INSC 1133', 'https://www.verdictum.in/pdf_upload/2425320242025-09-19-111-1745119.pdf', '18b2a6518ccfba40ae6a73f61f7be9aebcf614cbe37ba90bb3428c75de73b348');
  p := pg_temp.psg(s, 'Paras 8 and 8.1', 'It is mandatory that the demand in the statutory notice has to be the very amount of the cheque. After mentioning the exact cheque amount, the sender of the service may claim in the notice amounts such as legal charges, notice charges, interest and such other additional amounts, provided the cheque amount is specified to be demanded for payment.');
  PERFORM pg_temp.rule('demand_amount', 'The notice must demand the exact cheque amount', '{}', '2025-09-19', p);
  s := pg_temp.src('JUDGMENT', 'Dashrathbhai Trikambhai Patel v. Hitesh Mahendrabhai Patel', 'Criminal Appeal No. 1497 of 2022, 11 October 2022', 'https://api.sci.gov.in/supremecourt/2022/12508/12508_2022_2_1501_38899_Judgement_11-Oct-2022.pdf', '2eb7ed91f9e8ef3329fe620b9e5220463fe91f0b77cfc6661462b3ab60a37f57');
  p := pg_temp.psg(s, 'Para 30(ii)', 'If the drawer of the cheque pays a part or whole of the sum between the period when the cheque is drawn and when it is encashed upon maturity, then the legally enforceable debt on the date of maturity would not be the sum represented on the cheque;');
  PERFORM pg_temp.rule('part_payment', 'Part payment before the cheque is presented', '{}', '2022-10-11', p);
  s := pg_temp.src('JUDGMENT', 'e-Digest on Cases under Section 138, Gujarat State Judicial Academy', 'Page 93, items 14.1 and 14.3', 'https://gsja.nic.in/gsjanew/files/8%20NI_Act_Final_1542021.pdf', 'fa41b793b73404a128f5f68ea10e1b5ae1f15f099ac302f5fd6cafb07c40458b');
  p := pg_temp.psg(s, 'Items 14.1 and 14.3', 'Account closed, stop payment are species of the genus in sufficient fund. [...] dishonour of cheque on the ground of non-resemblance of signature will also attract offence u/s 138 N.I. Act. Subject to rebuttal evidence of defence');
  PERFORM pg_temp.rule('other_reasons', 'Other reasons covered by case law', '{"also":["stopped","closed","signature"]}', '2012-01-01', p, 'A digest, not the judgments. It cites NEPC Micon (1999) and Laxmi Dyechem (2012). Read those before relying on this.');

  -- ---- settlement ----
  s := pg_temp.src('JUDGMENT', 'Sanjabij Tari v. Kishore S. Borcar', '2025 INSC 1158', 'https://www.livelaw.in/pdf_upload/2025-livelaw-sc-952-sanjabij-tari-v-kishore-s-borcar-25-sep-2025-627494.pdf', 'f070f0bfb5d8e188d119ffbcd9b4cc5149cea8a1f5d771f917a54a944d6f2082');
  p := pg_temp.psg(s, 'Para 38', '(a) If the accused pays the cheque amount before recording of his evidence (namely defence evidence), then the Trial Court may allow compounding of the offence without imposing any cost or penalty on the accused. (b) If the accused makes the payment of the cheque amount post the recording of his evidence but prior to the pronouncement of judgment by the Trial Court, the Magistrate may allow compounding of the offence on payment of additional 5% of the cheque amount with the Legal Services Authority or such other Authority as the Court deems fit. (c) Similarly, if the payment of cheque amount is made before the Sessions Court or a High Court in Revision or Appeal, such Court may compound the offence on the condition that the accused pays 7.5% of the cheque amount by way of costs. (d) Finally, if the cheque amount is tendered before this Court, the figure would increase to 10% of the cheque amount.');
  PERFORM pg_temp.rule('settlement_costs', 'Extra cost of settling, by stage', '{"stages":[{"when":"Before the accused''s evidence is recorded","percent":0},{"when":"After that, before the trial court''s judgment","percent":5},{"when":"In the Sessions Court or High Court, on appeal or revision","percent":7.5},{"when":"In the Supreme Court","percent":10}]}', '2025-11-01', p,
    'Courts were told to apply this by 1 November 2025. Under para 39 the court may suggest settlement. Whether it can go ahead without the complainant''s agreement is not decided here.');

  -- ---- court calendars ----
  s := pg_temp.src('CALENDAR', 'Holidays for Delhi District Courts, 2026', 'Delhi High Court Notification No. 39/I-G-4/Genl.-1/DHC, 4 October 2025', 'https://delhihighcourt.nic.in/files/2025-10/announcements/39.pdf', '2d36dce2e21f3a158908a0da253bb9653f05d810df9577887e151a060ab8c63f');
  p := pg_temp.psg(s, 'Schedule', 'All Sundays [...] Second Saturdays');
  INSERT INTO legal_rule (rule_key, title, version, value, effective_from, effective_to, passage_id, note) VALUES ('court_week.DELHI', 'Weekly holidays, Delhi district courts', 1, '{"closed_saturdays":[2]}', '2026-01-01', '2026-12-31', p, 'Court vacations are not included.');
  INSERT INTO holiday (court_id, day, name, source_id) SELECT 'DELHI', d::date, n, s FROM (VALUES
    ('2026-01-01','New Year''s Day'),('2026-01-02','Local Holiday'),('2026-01-26','Republic Day'),('2026-02-15','Maha Shivratri'),('2026-03-04','Holi'),('2026-03-05','Local Holiday'),
    ('2026-03-21','Id-ul-Fitr'),('2026-03-26','Ram Navmi'),('2026-03-31','Mahavir Jayanti'),('2026-04-03','Good Friday'),('2026-05-01','Budha Purnima'),('2026-05-27','Id-ul-Zuha (Bakrid)'),
    ('2026-06-26','Muharram'),('2026-08-15','Independence Day'),('2026-08-26','Milad-un-Nabi or Id-e-Milad'),('2026-08-28','Raksha Bandhan'),('2026-09-04','Janmashtami'),('2026-10-02','Mahatma Gandhi''s Birthday'),
    ('2026-10-19','Mahashtami'),('2026-10-20','Dussehra'),('2026-10-21','Local Holiday'),('2026-10-26','Maharishi Valmiki''s Birthday'),('2026-11-07','Local Holiday'),('2026-11-08','Diwali'),
    ('2026-11-09','Govardhan Puja'),('2026-11-10','Local Holiday'),('2026-11-11','Bhai Duj'),('2026-11-12','Local Holiday'),('2026-11-24','Guru Nanak''s Birthday'),('2026-12-25','Christmas Day')) x(d, n);
  s := pg_temp.src('CALENDAR', 'Delhi courts: 2 and 3 March 2026 holidays', 'Delhi High Court Notification No. 64/G-4/Genl.-I/DHC, 27 February 2026', 'https://delhihighcourt.nic.in/files/2026-02/announcements/64-g-4-genl.-i.pdf', '31dd8315fd8d38cb0fb90d19e1cbffec38d3b2edac3847b3105cd0a35a4f75a0');
  INSERT INTO holiday (court_id, day, name, source_id, open) VALUES ('DELHI','2026-03-02','Declared holiday',s,false), ('DELHI','2026-03-03','Declared holiday',s,false), ('DELHI','2026-03-14','Sitting day in place of 2 March',s,true), ('DELHI','2026-04-11','Sitting day in place of 3 March',s,true);
  s := pg_temp.src('CALENDAR', 'Delhi courts: 28 May 2026 holiday', 'Delhi High Court Notification No. 77/I-G-4/Genl.-I/DHC, 26 May 2026', 'https://delhicourts.nic.in/important-updates', '2cb145c6d243794c2e2e2dbf4b300631c9e067eebdbed3919bcd7e987442c33a');
  INSERT INTO holiday (court_id, day, name, source_id, open) VALUES ('DELHI','2026-05-28','Id-ul-Zuha (Bakrid), added',s,false), ('DELHI','2026-08-08','Sitting day in place of 28 May',s,true);
  s := pg_temp.src('CALENDAR', 'Delhi courts: 27 August 2026 holiday', 'Delhi High Court Notification No. 85/G-4/Genl.-I/DHC, 21 August 2026', 'https://delhihighcourt.nic.in/files/2026-08/announcements/85.pdf', '1ecee4677b8a0f2fc8266561f064d7610793a3816a56fdee8d65069a1cdd19dd');
  INSERT INTO holiday (court_id, day, name, source_id) VALUES ('DELHI','2026-08-27','Declared holiday',s);
  s := pg_temp.src('CALENDAR', 'Delhi courts: 11 and 12 September 2026 holidays', 'Delhi High Court Notification No. 86/G-4/Genl.-I/DHC, 8 September 2026', 'https://delhihighcourt.nic.in/files/2026-09/announcements/notification_regarding_11.09.2026.pdf', '9153b1fea08e63cf363f88666b2cbe17231b79776e2e85e4625b3afa96b64c3c');
  INSERT INTO holiday (court_id, day, name, source_id, open) VALUES ('DELHI','2026-09-11','BRICS Summit',s,false), ('DELHI','2026-09-12','BRICS Summit (replaces the earlier sitting day)',s,false), ('DELHI','2026-10-10','Sitting day in place of 11 September',s,true), ('DELHI','2026-11-14','Sitting day in place of 12 September',s,true);
  s := pg_temp.src('CALENDAR', 'Delhi courts: 16 November 2026 holiday', 'Delhi High Court Notification No. 110/G-4/Genl.-I/DHC, 11 November 2026', 'https://www.delhihighcourt.nic.in/files/2026-11/announcements/chhath_puja_court_holiday_notification.pdf', '2ca7d5429c47852d06ef11c1e91cd1d46f77745b91b652d338035860393e896c');
  INSERT INTO holiday (court_id, day, name, source_id, open) VALUES ('DELHI','2026-11-16','Chhath Puja',s,false), ('DELHI','2026-12-12','Sitting day in place of 16 November',s,true);
  s := pg_temp.src('CALENDAR', 'Delhi courts: 14 December 2026 holiday', 'Delhi High Court Notification No. 115/G-4/Genl.-I/DHC, 13 December 2026', 'https://www.delhihighcourt.nic.in/files/2026-12/announcements/notification_of_holiday_on_14th_dec_2026.pdf', '457103c711e87b19e980df3b661af29e20398df4debc82a8a157e3db562aae44');
  INSERT INTO holiday (court_id, day, name, source_id) VALUES ('DELHI','2026-12-14','Martyrdom Day of Sri Guru Tegh Bahadur Ji',s);

  s := pg_temp.src('CALENDAR', 'Subordinate Courts of Punjab, Haryana and U.T. Chandigarh, Calendar 2026', 'Punjab and Haryana High Court, Calendar 2026: District Courts', 'https://highcourtchd.gov.in/sub_pages/top_menu/about/calendar/DC%20Calendar%20RED.pdf', 'ef6f65a5d2d95bcc4350b433cfd08dfbd65f42c21fa5a0ab9bf5073faa1b30aa');
  p := pg_temp.psg(s, 'Note', 'Sundays, 2nd & 4th Saturdays, Gazetted Holidays and Winter Spell are shown in Red Colour.');
  INSERT INTO legal_rule (rule_key, title, version, value, effective_from, effective_to, passage_id, note) VALUES ('court_week.GURUGRAM', 'Weekly holidays, Haryana district courts', 1, '{"closed_saturdays":[2,4]}', '2026-01-01', '2026-12-31', p, 'Court vacations are not included, apart from the winter spell. Later changes during 2026 were not searched for as fully as for Delhi.');
  INSERT INTO holiday (court_id, day, name, source_id) SELECT 'GURUGRAM', d::date, n, s FROM (VALUES
    ('2026-01-01','New Year Day'),('2026-01-26','Republic Day'),('2026-02-01','Guru Ravi Dass Jayanti'),('2026-02-15','Maha Shivratri'),('2026-03-03','Holi'),('2026-03-04','Hola'),('2026-03-21','Id-u''l-Fitr'),
    ('2026-03-26','Ram Navami'),('2026-03-31','Mahavir Jayanti'),('2026-04-14','Baisakhi / Dr. Ambedkar''s Jayanti'),('2026-05-28','Id-ul-Zuha (Bakrid)'),('2026-06-18','Martyrdom Day of Sri Guru Arjan Dev Ji'),
    ('2026-08-15','Independence Day'),('2026-09-04','Sri Krishan Janmashtami'),('2026-10-02','Mahatma Gandhi''s Jayanti'),('2026-10-20','Dussehra'),('2026-10-26','Maharishi Valmiki Jayanti'),('2026-11-08','Diwali'),
    ('2026-11-09','Vishwakarma Day'),('2026-11-24','Birthday of Sri Guru Nanak Dev Ji'),('2026-12-14','Martyrdom Day of Sri Guru Teg Bahadur Ji'),('2026-12-25','Christmas'),
    ('2026-12-26','Winter Spell'),('2026-12-27','Winter Spell'),('2026-12-28','Winter Spell'),('2026-12-29','Winter Spell'),('2026-12-30','Winter Spell'),('2026-12-31','Winter Spell')) x(d, n);
  s := pg_temp.src('CALENDAR', 'Local holidays in the Sessions Divisions of Punjab and Haryana, 2026', 'Punjab and Haryana High Court letter of 24 December 2025, Haryana list, item 6', 'https://cdnbbsr.s3waas.gov.in/s3ec02326fb04c3abf030fe3f4e341f39b/uploads/2025/12/2025123198.pdf', '5b89b33d5211055bf1107a2587a44845562115442428ced34ae8e937aae51cfb');
  INSERT INTO holiday (court_id, day, name, source_id) VALUES ('GURUGRAM','2026-08-28','Raksha Bandhan (local)',s), ('GURUGRAM','2026-10-19','Maha Ashtami (local)',s);

  UPDATE legal_source l SET sha256 = encode(sha256(convert_to((SELECT string_agg(text, E'\n' ORDER BY locator) FROM source_passage WHERE source_id = l.id), 'UTF8')), 'hex') WHERE sha256_of = 'PASSAGES';
END $law$;
