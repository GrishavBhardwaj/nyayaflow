package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import nyayaflow.Checklist.Fact;
import nyayaflow.Checklist.Outcome;
import nyayaflow.Checklist.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Uses the real rule and holiday rows, so a wrong row fails here as well as a wrong sum. */
@SpringBootTest
@AutoConfigureMockMvc
class ChecklistTest {
    @Autowired MockMvc web;
    @Autowired JdbcClient db;
    @Autowired UserDetailsService users;
    @Autowired ObjectMapper json;
    @Autowired Checks checks;
    static final Path CASES = Path.of(System.getenv().getOrDefault("CASES_DIR", "../cases"));
    Map<String, Checklist.Rule> rules;
    CourtCalendar delhi, gurugram;

    @BeforeEach void load() { rules = checks.rules(d("2026-12-23")); delhi = checks.calendar("DELHI"); gurugram = checks.calendar("GURUGRAM"); }

    static LocalDate d(String s) { return LocalDate.parse(s); }

    // ---- 32 cases against the answers worked by hand ----

    @TestFactory List<DynamicTest> everyCaseMatchesTheHandWorkedAnswers() throws Exception {
        JsonNode answers = json.readTree(Files.readString(CASES.resolve("answers.json")));
        List<DynamicTest> tests = new ArrayList<>();
        try (var dirs = Files.list(CASES)) {
            for (Path dir : dirs.filter(p -> Files.exists(p.resolve("case.json"))).sorted().toList()) tests.add(DynamicTest.dynamicTest(dir.getFileName().toString(), () -> {
                JsonNode file = json.readTree(Files.readString(dir.resolve("case.json"))), expected = answers.get(dir.getFileName().toString());
                assertNotNull(expected, "no hand-worked answer");
                String court = file.get("court").asString();
                var got = new HashMap<String, Result>();
                for (Result r : new Checklist(facts(file), 0, court, rules, court.equals("DELHI") ? delhi : gurugram).run()) got.put(r.key() + (expected.has(r.key() + "#" + r.cheque()) ? "#" + r.cheque() : ""), r);
                List<String> wrong = new ArrayList<>();
                expected.propertyStream().forEach(e -> {
                    Result r = got.remove(e.getKey());
                    if (r == null) { wrong.add(e.getKey() + ": not checked"); return; }
                    if (!r.outcome().name().equals(e.getValue().get("outcome").asString())) wrong.add(e.getKey() + ": expected " + e.getValue().get("outcome").asString() + ", got " + r.outcome() + " " + r.summary());
                    if (e.getValue().has("last")) {
                        var days = new TreeSet<String>();
                        e.getValue().get("last").forEach(x -> days.add(x.asString()));
                        var mine = new TreeSet<>(r.readings().stream().filter(x -> x.lastDay() != null).map(x -> x.lastDay().toString()).toList());
                        if (!days.equals(mine)) wrong.add(e.getKey() + ": expected last day " + days + ", got " + mine);
                    }
                    if (r.readings().isEmpty() || r.readings().stream().anyMatch(x -> x.steps().isEmpty())) wrong.add(e.getKey() + ": no steps shown");
                });
                got.values().forEach(r -> wrong.add(r.key() + ": " + r.outcome() + " but the hand-worked answers do not mention it"));
                assertEquals(List.of(), wrong);
            }));
        }
        assertEquals(32, tests.size());
        return tests;
    }

    /** Measures, does not judge: what the checklist would say if nobody corrected the AI's readings. evals/report.mjs reads the lines it prints. */
    @Test void reportsTheChecklistOnUncorrectedAiReadings() throws Exception {
        Path evals = Path.of(System.getenv().getOrDefault("EVALS_DIR", "../evals")).resolve("recorded");
        JsonNode answers = json.readTree(Files.readString(CASES.resolve("answers.json")));
        int all = 0;
        try (var dirs = Files.list(evals)) {
            for (Path dir : dirs.sorted().toList()) {
                String ref = dir.getFileName().toString();
                JsonNode file = json.readTree(Files.readString(CASES.resolve(ref).resolve("case.json"))), expected = answers.get(ref);
                List<Fact> read = new ArrayList<>();
                for (JsonNode doc : file.get("documents")) {
                    Path answer = dir.resolve(doc.get("file").asString() + ".json");
                    if (!Files.exists(answer)) { System.out.println("READINGS " + ref + " MISSING " + answer.getFileName()); continue; }
                    UUID id = UUID.randomUUID();
                    for (JsonNode x : json.readTree(Files.readString(answer)).get("fields")) if (!x.get("value").isNull()) read.add(new Fact(UUID.randomUUID(), id, doc.get("type").asString(), x.get("key").asString(), x.get("item").asInt(), x.get("value").asString()));
                }
                String court = file.get("court").asString();
                var got = new HashMap<String, Result>();
                for (Result r : new Checklist(read, 0, court, rules, court.equals("DELHI") ? delhi : gurugram).run()) got.put(r.key() + (expected.has(r.key() + "#" + r.cheque()) ? "#" + r.cheque() : ""), r);
                for (var e : expected.propertyStream().toList()) {
                    all++;
                    Result r = got.remove(e.getKey());
                    var days = new TreeSet<String>(); var mine = new TreeSet<String>();
                    if (e.getValue().has("last")) e.getValue().get("last").forEach(x -> days.add(x.asString()));
                    if (r != null) r.readings().stream().filter(x -> x.lastDay() != null).forEach(x -> mine.add(x.lastDay().toString()));
                    boolean same = r != null && r.outcome().name().equals(e.getValue().get("outcome").asString()), dates = !e.getValue().has("last") || days.equals(mine);
                    System.out.println("READINGS " + ref + " " + e.getKey() + " outcome=" + (same ? "ok" : "WRONG expected " + e.getValue().get("outcome").asString() + " got " + (r == null ? "nothing" : r.outcome())) + (e.getValue().has("last") ? " dates=" + (dates ? "ok" : "WRONG expected " + days + " got " + mine) : ""));
                }
                got.keySet().forEach(k -> System.out.println("READINGS " + ref + " " + k + " EXTRA"));
            }
        }
        assertTrue(all > 0);
    }

    static List<Fact> facts(JsonNode file) {
        List<Fact> list = new ArrayList<>();
        for (JsonNode doc : file.get("documents")) {
            UUID id = UUID.randomUUID();
            for (JsonNode e : doc.get("expected")) if (!e.get("value").isNull()) list.add(new Fact(UUID.randomUUID(), id, doc.get("type").asString(), e.get("key").asString(), e.get("item").asInt(), e.get("value").asString()));
        }
        return list;
    }

    // ---- limits, a day either side, against a separate and slower way of counting ----

    record Dates(LocalDate cheque, LocalDate presented, LocalDate memo, LocalDate sent, LocalDate served, LocalDate filed) {}

    private Result check(String key, Dates x, String court) {
        UUID c = UUID.randomUUID(), m = UUID.randomUUID(), p = UUID.randomUUID();
        var f = List.of(fact(c, "COMPLAINT", "cheque_number", "1"), fact(c, "COMPLAINT", "cheque_date", x.cheque()), fact(m, "RETURN_MEMO", "cheque_number", "1"), fact(m, "RETURN_MEMO", "presentation_date", x.presented()),
            fact(m, "RETURN_MEMO", "memo_date", x.memo()), fact(p, "POSTAL_PROOF", "dispatch_date", x.sent()), fact(p, "POSTAL_PROOF", "delivery_status", "Item Delivered"), fact(p, "POSTAL_PROOF", "delivery_date", x.served()), fact(c, "COMPLAINT", "filing_date", x.filed()));
        return new Checklist(f, 0, court, rules, court.equals("DELHI") ? delhi : gurugram).run().stream().filter(r -> r.key().equals(key)).findFirst().orElseThrow();
    }
    private static Fact fact(UUID doc, String type, String key, Object value) { return new Fact(UUID.randomUUID(), doc, type, key, 1, value.toString()); }

    private static LocalDate walk(LocalDate from, int days) { LocalDate at = from; for (int counted = 0; counted < days; counted++) at = LocalDate.ofEpochDay(at.toEpochDay() + 1); return at; }
    /** Walks forward until the same date comes round, or the month after it starts. */
    private static LocalDate walkMonth(LocalDate from) {
        LocalDate at = LocalDate.ofEpochDay(from.toEpochDay() + 1);
        int target = from.getMonthValue() % 12 + 1;
        while (at.getMonthValue() != target) at = LocalDate.ofEpochDay(at.toEpochDay() + 1);
        while (at.getDayOfMonth() != from.getDayOfMonth() && LocalDate.ofEpochDay(at.toEpochDay() + 1).getMonthValue() == target) at = LocalDate.ofEpochDay(at.toEpochDay() + 1);
        return at;
    }

    @Test void everyStartingDayOfTheYearIsRightOnBothSidesOfEachLimit() {
        int closedSeen = 0;
        for (String court : List.of("DELHI", "GURUGRAM")) {
            CourtCalendar cal = court.equals("DELHI") ? delhi : gurugram;
            for (LocalDate memo = d("2026-01-01"); memo.isBefore(d("2026-10-15")); memo = memo.plusDays(1)) {
                LocalDate last = walk(memo, 30);
                var base = new Dates(memo.minusDays(5), memo.minusDays(1), memo, last, last.plusDays(2), last.plusDays(30));
                closedSeen += edge("notice_in_time", base, last, court, cal, true);
                LocalDate served = memo, payBy = walk(served, 15), file = walkMonth(walk(payBy, 1));
                var b2 = new Dates(memo.minusDays(5), memo.minusDays(1), memo, memo, served, file);
                closedSeen += edge("not_late", b2, file, court, cal, false);
                assertEquals(Outcome.FAIL, check("not_too_early", new Dates(b2.cheque(), b2.presented(), memo, memo, served, payBy), court).outcome(), "filed on the last day to pay, " + payBy);
                assertEquals(Outcome.PASS, check("not_too_early", new Dates(b2.cheque(), b2.presented(), memo, memo, served, payBy.plusDays(1)), court).outcome());
            }
        }
        assertTrue(closedSeen > 100, "holidays were exercised");
    }

    private int edge(String key, Dates b, LocalDate last, String court, CourtCalendar cal, boolean notice) {
        assertEquals(Outcome.PASS, check(key, move(b, last.minusDays(1), notice), court).outcome(), key + " day before " + last);
        Result on = check(key, move(b, last, notice), court);
        assertEquals(Outcome.PASS, on.outcome(), key + " on " + last);
        assertEquals(last, on.readings().getFirst().lastDay());
        LocalDate next = last.plusDays(1);
        while (cal.closed(next).isPresent()) next = next.plusDays(1);
        boolean closed = cal.closed(last).isPresent();
        assertEquals(closed ? Outcome.UNCLEAR : Outcome.FAIL, check(key, move(b, last.plusDays(1), notice), court).outcome(), key + " day after " + last);
        assertEquals(closed ? Outcome.UNCLEAR : Outcome.FAIL, check(key, move(b, next, notice), court).outcome(), key + " next open day " + next);
        assertEquals(Outcome.FAIL, check(key, move(b, next.plusDays(1), notice), court).outcome(), key + " after the next open day " + next);
        return closed ? 1 : 0;
    }
    private static Dates move(Dates b, LocalDate to, boolean notice) { return notice ? new Dates(b.cheque(), b.presented(), b.memo(), to, b.served(), b.filed()) : new Dates(b.cheque(), b.presented(), b.memo(), b.sent(), b.served(), to); }

    @Test void monthsEndWhereTheJudgmentsSay() {
        assertEquals(d("1995-11-15"), Checklist.monthsAfter(d("1995-10-15"), 1, true), "Saketh, quoted in Econ Antri para 5");
        assertEquals(d("2006-06-30"), Checklist.monthsAfter(d("2005-12-31"), 6, true), "Rameshchandra Joshi");
        assertEquals(d("2006-06-30"), Checklist.monthsAfter(d("2005-12-31"), 6, false), "no 31 June, so nothing to take away");
        assertEquals(d("1995-05-16"), Checklist.monthsAfter(d("1994-11-17"), 6, false), "K.V. Muhammed Kunhi, quoted in Rameshchandra Joshi");
        assertEquals(d("2028-02-29"), Checklist.monthsAfter(d("2027-11-30"), 3, true), "leap year");
        assertEquals(d("2027-02-28"), Checklist.monthsAfter(d("2027-01-31"), 1, true));
        assertEquals(d("2028-02-28"), Checklist.monthsAfter(d("2028-01-29"), 1, false), "29 February exists, so one day earlier");
    }

    @Test void calendarsFollowTheNotifications() {
        assertEquals("Budha Purnima", delhi.closed(d("2026-05-01")).orElseThrow());
        assertTrue(gurugram.closed(d("2026-05-01")).isEmpty(), "not a holiday in Gurugram");
        assertTrue(delhi.closed(d("2026-04-03")).isPresent() && gurugram.closed(d("2026-04-03")).isEmpty(), "Good Friday");
        assertEquals("second Saturday", delhi.closed(d("2026-06-13")).orElseThrow());
        for (String day : List.of("2026-03-14", "2026-04-11", "2026-08-08", "2026-10-10", "2026-11-14", "2026-12-12")) { assertTrue(delhi.closed(d(day)).isEmpty(), day + " was a sitting day"); assertTrue(gurugram.closed(d(day)).isPresent(), day); }
        assertTrue(delhi.closed(d("2026-04-25")).isEmpty() && gurugram.closed(d("2026-04-25")).isPresent(), "fourth Saturday");
        assertTrue(delhi.closed(d("2026-09-12")).isPresent(), "the sitting day was withdrawn");
        assertEquals(d("2026-11-13"), delhi.nextOpen(d("2026-11-06")).orElseThrow(), "across Diwali week");
        assertTrue(gurugram.nextOpen(d("2026-12-25")).isEmpty(), "the calendar ends inside the winter spell");
        assertThrows(IllegalArgumentException.class, () -> delhi.closed(d("2027-01-01")));
        for (LocalDate s = d("2026-01-04"); s.getYear() == 2026; s = s.plusWeeks(1)) { assertEquals(DayOfWeek.SUNDAY, s.getDayOfWeek()); assertTrue(delhi.closed(s).isPresent() && gurugram.closed(s).isPresent()); }
    }

    @Test void outsideTheCalendarItSaysSo() {
        var x = new Dates(d("2026-11-20"), d("2026-11-25"), d("2026-11-26"), d("2026-12-01"), d("2026-12-04"), d("2027-01-20")); // last day 20 January 2027
        assertEquals(Outcome.PASS, check("not_late", x, "DELHI").outcome(), "in time needs no calendar");
        assertEquals(Outcome.UNCLEAR, check("not_late", new Dates(x.cheque(), x.presented(), x.memo(), x.sent(), x.served(), d("2027-01-21")), "DELHI").outcome());
    }

    @Test void statusWordsAreNotMistakenForDelivery() {
        for (String status : List.of("Not delivered", "Undelivered", "Could not be delivered", "Item Booked")) {
            UUID c = UUID.randomUUID(), p = UUID.randomUUID();
            var f = List.of(fact(c, "COMPLAINT", "cheque_number", "1"), fact(c, "COMPLAINT", "filing_date", "2026-05-20"), fact(p, "POSTAL_PROOF", "dispatch_date", "2026-04-01"), fact(p, "POSTAL_PROOF", "delivery_status", status), fact(p, "POSTAL_PROOF", "delivery_date", "2026-04-04"));
            assertEquals(Outcome.UNCLEAR, new Checklist(f, 0, "DELHI", rules, delhi).run().stream().filter(r -> r.key().equals("not_late")).findFirst().orElseThrow().outcome(), status);
        }
    }

    // ---- which law applies ----

    @Test void theOldLawEndsOn30June2024() {
        record Want(String filed, String procedure, String evidence, String certificate) {}
        for (Want w : List.of(new Want("2024-06-30", "CrPC", "Evidence Act", "65B"), new Want("2024-07-01", "BNSS", "BSA", "63(4)"), new Want("2024-07-02", "BNSS", "BSA", "63(4)"), new Want("2018-08-31", "CrPC", "Evidence Act", "65B"))) {
            UUID c = UUID.randomUUID();
            var items = new Checklist(List.of(fact(c, "COMPLAINT", "cheque_number", "1"), fact(c, "COMPLAINT", "cheque_amount", "185000.45"), fact(c, "COMPLAINT", "filing_date", w.filed())), 0, "DELHI", checks.rules(d(w.filed())), delhi).applicable();
            var by = new HashMap<String, Checklist.Item>();
            items.forEach(i -> by.put(i.key(), i));
            assertTrue(by.get("procedure_law").answer().contains(w.procedure()), w + " " + items);
            assertTrue(by.get("evidence_law").answer().contains(w.evidence()), w + " " + items);
            assertTrue(items.stream().anyMatch(i -> i.title().startsWith("Certificate") && i.answer().contains(w.certificate())), w.toString());
            assertEquals(!w.procedure().equals("CrPC"), by.containsKey("no_hearing_first"));
            assertEquals(!w.filed().startsWith("2018"), by.containsKey("interim_compensation"), "section 143A began on 1 September 2018");
            assertTrue(items.stream().allMatch(i -> i.steps().stream().anyMatch(s -> s.rule() != null)), "each point names its rule");
        }
        UUID c = UUID.randomUUID();
        var items = new Checklist(List.of(fact(c, "COMPLAINT", "cheque_number", "1")), 0, "DELHI", rules, delhi).applicable();
        assertEquals(List.of("Not known", "Not known"), items.stream().map(Checklist.Item::answer).toList(), "no filing date, no guess");
        c = UUID.randomUUID(); // 20% of 1,85,000.45 is 37,000.09
        assertTrue(new Checklist(List.of(fact(c, "COMPLAINT", "cheque_number", "1"), fact(c, "COMPLAINT", "cheque_amount", "185000.45"), fact(c, "COMPLAINT", "filing_date", "2026-04-20")), 0, "DELHI", rules, delhi).applicable().stream().anyMatch(i -> i.answer().equals("Up to 20%, ₹37,000.09")));
    }

    // ---- settlement ----

    @Test void settlementCostsFollowTheStage() {
        UUID c = UUID.randomUUID();
        var s = new Checklist(List.of(fact(c, "COMPLAINT", "cheque_number", "1"), fact(c, "COMPLAINT", "cheque_amount", "185000"), new Fact(UUID.randomUUID(), c, "COMPLAINT", "cheque_number", 2, "2"), new Fact(UUID.randomUUID(), c, "COMPLAINT", "cheque_amount", 2, "0.10")), 0, "DELHI", rules, delhi).settlement(rules.get("settlement_costs"));
        // By hand on 1,85,000.10: 5% is 9,250.005, 7.5% is 13,875.0075, 10% is 18,500.01.
        assertEquals(List.of("0.00", "9250.01", "13875.01", "18500.01"), s.stream().map(x -> x.extra().toPlainString()).toList());
        assertEquals(new BigDecimal("203500.11"), s.getLast().total());
        assertEquals("₹1,85,000", Checklist.rupees(new BigDecimal("185000")));
        assertEquals("₹12,34,56,789.50", Checklist.rupees(new BigDecimal("123456789.5")));
    }

    // ---- through the app ----

    @Test void runsAreStoredFrozenAndMarkedStale() throws Exception {
        var clerk = (Security.User) users.loadUserByUsername("clerk");
        var judge = (Security.User) users.loadUserByUsername("judge");
        String ref = "T-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), url = "/api/cases/" + ref + "/checks";
        UUID caseId = db.sql("INSERT INTO case_file (reference, title, court_id, synthetic, created_by) VALUES (?,'t','DELHI',true,?) RETURNING id").params(ref, clerk.id()).query(UUID.class).single();
        web.perform(post(url).with(user(clerk)).with(csrf())).andExpect(status().isBadRequest()); // nothing confirmed yet
        UUID filed = store(db, caseId, clerk, json.readTree(Files.readString(CASES.resolve("DL-2026-009/case.json"))));
        for (String name : List.of("lawyer", "admin")) web.perform(post(url).with(user((Security.User) users.loadUserByUsername(name))).with(csrf())).andExpect(status().isForbidden());
        web.perform(post(url).with(user(judge)).with(csrf())).andExpect(status().isCreated()).andExpect(jsonPath("$.version").value(1));
        web.perform(get(url).with(user(judge))).andExpect(status().isOk()).andExpect(jsonPath("$.stale").value(false)).andExpect(jsonPath("$.run.settlement[1].percent").value(5)).andExpect(jsonPath("$.run.applicable[0].answer").value(org.hamcrest.Matchers.containsString("BNSS")))
            .andExpect(jsonPath("$.results[?(@.checkKey=='not_late')].outcome").value("UNCLEAR")).andExpect(jsonPath("$.rules[0].status").value("unverified"));
        for (String sql : List.of("UPDATE check_result SET outcome = 'PASS'", "DELETE FROM check_step", "UPDATE check_run SET version = 9", "INSERT INTO holiday (court_id, day, name, source_id) SELECT 'DELHI', '2026-06-01', 'x', id FROM legal_source LIMIT 1",
            "UPDATE legal_rule SET value = '{}'")) assertThrows(DataAccessException.class, () -> db.sql(sql).update(), sql);
        db.sql("INSERT INTO field_confirmation (field_id, version, decision, value, page_no, box, confirmed_by) VALUES (?,2,'CORRECTED','2026-04-30',1,'[0.1,0.1,0.2,0.2]',?)").params(filed, clerk.id()).update();
        web.perform(get(url).with(user(clerk))).andExpect(jsonPath("$.stale").value(true)); // the old result stays, marked
        web.perform(post(url).with(user(clerk)).with(csrf())).andExpect(jsonPath("$.version").value(2));
        web.perform(get(url).with(user(clerk))).andExpect(jsonPath("$.stale").value(false)).andExpect(jsonPath("$.results[?(@.checkKey=='not_late')].outcome").value("PASS"));
        assertEquals(2, db.sql("SELECT count(*) FROM audit_log WHERE action = 'CHECKS_RUN' AND entity_id = ?").param(caseId.toString()).query(Integer.class).single());
    }

    /** Stores a case's answer key as confirmed facts and returns the filing-date field. */
    static UUID store(JdbcClient db, UUID caseId, Security.User clerk, JsonNode file) {
        UUID filing = null;
        db.sql("INSERT INTO prompt_version (sha256, content) VALUES ('test','{}') ON CONFLICT DO NOTHING").update();
        for (JsonNode doc : file.get("documents")) {
            UUID id = UUID.randomUUID(), run = UUID.randomUUID();
            db.sql("INSERT INTO document (id, case_id, doc_type, original_name, media_type, sha256, size_bytes, page_count, status, uploaded_by) VALUES (?,?,?,'a.pdf','application/pdf',?,1,1,'CONFIRMED',?)").params(id, caseId, doc.get("type").asString(), id.toString(), clerk.id()).update();
            db.sql("INSERT INTO agent_run (id, case_id, document_id, agent, provider, requested_model, prompt_sha256, input_sha256, job_folder, status, created_by) VALUES (?,?,?,'test','test','test','test','test',?,'PREPARED',?)").params(run, caseId, id, run.toString(), clerk.id()).update();
            int n = 0;
            for (JsonNode e : doc.get("expected")) {
                String value = e.get("value").isNull() ? null : e.get("value").asString(), key = e.get("key").asString();
                UUID field = db.sql("INSERT INTO extracted_field (document_id, agent_run_id, field_key, item, sort_no, label, data_type, value, verbatim, page_no, location_source, text_check, value_check) VALUES (?,?,?,?,?,?,'TEXT',?,?,1,'NONE','NOT_CHECKED','NOT_CHECKED') RETURNING id").params(id, run, key, e.get("item").asInt(), n++, key, value, value).query(UUID.class).single();
                db.sql("INSERT INTO field_confirmation (field_id, version, decision, value, page_no, box, confirmed_by) VALUES (?,1,?,?,?,?::jsonb,?)").params(field, value == null ? "NOT_PRESENT" : "CONFIRMED", value, value == null ? null : 1, value == null ? null : "[0.1,0.1,0.2,0.2]", clerk.id()).update();
                if (key.equals("filing_date")) filing = field;
            }
            db.sql("UPDATE agent_run SET status = 'IMPORTED', output = '{}', output_sha256 = 'x', finished_at = now() WHERE id = ?").param(run).update();
        }
        return filing;
    }

    // ---- the law itself ----

    @Test void everyRuleAndHolidayHasASourceAndStartsUnverified() throws Exception {
        assertEquals(0, db.sql("SELECT count(*) FROM legal_rule WHERE rule_key <> 'section_map' AND (status <> 'unverified' OR passage_id IS NULL)").query(Integer.class).single());
        assertEquals(0, db.sql("SELECT count(*) FROM holiday WHERE status <> 'unverified' OR source_id IS NULL").query(Integer.class).single());
        assertEquals(0, db.sql("SELECT count(*) FROM legal_source WHERE url NOT LIKE 'https://%' OR length(sha256) <> 64").query(Integer.class).single());
        web.perform(get("/api/law").with(user(users.loadUserByUsername("lawyer")))).andExpect(status().isOk()).andExpect(jsonPath("$.rules.length()").value(org.hamcrest.Matchers.greaterThan(20)));
    }
}
