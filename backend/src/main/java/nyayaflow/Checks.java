package nyayaflow;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Feeds confirmed facts, rules and the court calendar to the checklist, and keeps what it says. */
@RestController
@RequestMapping("/api")
public class Checks {
    record CaseKey(UUID id, String reference, String title, String courtId, String courtName) {}
    record FactRow(UUID fieldId, UUID documentId, String docType, String fieldKey, int item, String value, int version) {}
    record RuleRow(UUID id, String ruleKey, int version, String value) {}
    record HolidayRow(LocalDate day, String name, boolean open) {}
    record WeekRow(LocalDate effectiveFrom, LocalDate effectiveTo, String value) {}
    record Input(List<FactRow> facts, Map<String, Checklist.Rule> rules, Checklist.Rule costs, CourtCalendar calendar, int unconfirmed, String sha256) {}

    record RunRow(UUID id, int version, String inputsSha256, @JsonRawValue String settlement, @JsonRawValue String applicable, String runBy, String runAt) {}
    record ResultRow(UUID id, String checkKey, String chequeNo, String title, String outcome, String summary) {}
    record StepRow(UUID checkId, int readingNo, String readingLabel, String readingOutcome, int stepNo, String description, LocalDate resultDate, UUID ruleId, UUID documentId, Integer pageNo) {}
    record RuleView(UUID id, String ruleKey, String title, int version, @JsonRawValue String value, LocalDate effectiveFrom, LocalDate effectiveTo, String status, String note, UUID passageId, String locator, String text, String sourceTitle, String citation, String url, LocalDate retrievedOn) {}
    record View(CaseKey file, RunRow run, boolean stale, int unconfirmed, List<ResultRow> results, List<StepRow> steps, List<RuleView> rules) {}

    static final String RULES = """
        SELECT r.id, r.rule_key, r.title, r.version, r.value::text AS value, r.effective_from, r.effective_to, r.status, r.note, CASE WHEN s.key IS NOT NULL THEN p.id END AS passage_id, p.locator, coalesce(r.quote, p.text) AS text, s.title AS source_title, s.citation, s.url, s.retrieved_on
        FROM legal_rule r JOIN source_passage p ON p.id = r.passage_id JOIN legal_source s ON s.id = p.source_id""";

    private final JdbcClient db;
    private final AuditLog audit;
    private final ObjectMapper json;

    Checks(JdbcClient db, AuditLog audit, ObjectMapper json) { this.db = db; this.audit = audit; this.json = json; }

    @GetMapping("/cases/{reference}/checks") @Transactional(readOnly = true)
    View view(@PathVariable String reference) {
        CaseKey c = find(reference);
        Input now = input(c);
        RunRow run = db.sql("SELECT r.id, r.version, r.inputs_sha256, r.settlement::text AS settlement, coalesce(r.applicable, '[]')::text AS applicable, u.display_name AS run_by, r.run_at::text AS run_at FROM check_run r JOIN app_user u ON u.id = r.run_by WHERE r.case_id = ? ORDER BY r.version DESC LIMIT 1")
            .param(c.id()).query(RunRow.class).optional().orElse(null);
        if (run == null) return new View(c, null, false, now.unconfirmed(), List.of(), List.of(), List.of());
        var results = db.sql("SELECT id, check_key, cheque_no, title, outcome, summary FROM check_result WHERE run_id = ? ORDER BY sort_no").param(run.id()).query(ResultRow.class).list();
        var steps = db.sql("""
            SELECT s.check_id, s.reading_no, s.reading_label, s.reading_outcome, s.step_no, s.description, s.result_date, s.rule_id, f.document_id, c.page_no
            FROM check_step s JOIN check_result r ON r.id = s.check_id LEFT JOIN extracted_field f ON f.id = s.source_field LEFT JOIN confirmed_fact c ON c.field_id = f.id
            WHERE r.run_id = ? ORDER BY r.sort_no, s.reading_no, s.step_no""").param(run.id()).query(StepRow.class).list();
        var rules = db.sql(RULES + " WHERE r.replaced_by IS NULL AND r.rule_key IN ('settlement_costs','settlement_consent') OR r.id IN (SELECT s.rule_id FROM check_step s JOIN check_result k ON k.id = s.check_id WHERE k.run_id = ?) OR r.id IN (SELECT (s->>'rule')::uuid FROM check_run c, jsonb_array_elements(c.applicable) i, jsonb_array_elements(i->'steps') s WHERE c.id = ?)").params(run.id(), run.id()).query(RuleView.class).list();
        return new View(c, run, !run.inputsSha256().equals(now.sha256()), now.unconfirmed(), results, steps, rules);
    }

    @PostMapping("/cases/{reference}/checks") @ResponseStatus(HttpStatus.CREATED) @Transactional
    Map<String, Integer> run(@PathVariable String reference, @AuthenticationPrincipal Security.User u) {
        CaseKey c = find(reference);
        db.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))").param(c.id().toString()).query(Integer.class).single(); // one run at a time per case
        Input in = input(c);
        Checklist list = checklist(in, c.courtId());
        if (list.cheques().isEmpty()) throw Problem.bad("Confirm the complaint or a cheque first. The checks use confirmed facts only.");
        int version = db.sql("SELECT coalesce(max(version), 0) + 1 FROM check_run WHERE case_id = ?").param(c.id()).query(Integer.class).single();
        UUID run = UUID.randomUUID();
        db.sql("INSERT INTO check_run (id, case_id, version, inputs_sha256, settlement, applicable, run_by) VALUES (?,?,?,?,?::jsonb,?::jsonb,?)").params(run, c.id(), version, in.sha256(), json.writeValueAsString(list.settlement(in.costs())), json.writeValueAsString(list.applicable()), u.id()).update();
        Map<String, Integer> tally = new HashMap<>();
        int sort = 0;
        for (var r : list.run()) {
            UUID id = UUID.randomUUID();
            tally.merge(r.outcome().name(), 1, Integer::sum);
            db.sql("INSERT INTO check_result (id, run_id, sort_no, check_key, cheque_no, title, outcome, summary) VALUES (?,?,?,?,?,?,?,?)").params(id, run, ++sort, r.key(), r.cheque(), r.title(), r.outcome().name(), r.summary()).update();
            for (int i = 0; i < r.readings().size(); i++) for (int j = 0; j < r.readings().get(i).steps().size(); j++) {
                var reading = r.readings().get(i);
                var s = reading.steps().get(j);
                db.sql("INSERT INTO check_step (check_id, reading_no, step_no, reading_label, reading_outcome, description, result_date, rule_id, source_field) VALUES (?,?,?,?,?,?,?,?,?)")
                    .params(id, i + 1, j + 1, reading.label(), reading.outcome().name(), s.text(), s.date(), s.rule(), s.field()).update();
            }
        }
        audit.add(u.username(), "CHECKS_RUN", "case", c.id(), Map.of("version", version, "inputs_sha256", in.sha256(), "outcomes", tally));
        return Map.of("version", version);
    }

    static Checklist checklist(Input in, String court) {
        return new Checklist(in.facts().stream().map(f -> new Checklist.Fact(f.fieldId(), f.documentId(), f.docType(), f.fieldKey(), f.item(), f.value())).toList(), in.unconfirmed(), court, in.rules(), in.calendar());
    }

    private Input input(CaseKey c) {
        var facts = db.sql("SELECT field_id, document_id, doc_type, field_key, item, value, version FROM confirmed_fact WHERE case_id = ? AND decision <> 'NOT_PRESENT' ORDER BY doc_type, document_id, item, field_key").param(c.id()).query(FactRow.class).list();
        int open = db.sql("SELECT count(*) FROM document WHERE case_id = ? AND status <> 'CONFIRMED'").param(c.id()).query(Integer.class).single();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        LocalDate filed = facts.stream().filter(f -> f.fieldKey().equals("filing_date")).map(f -> LocalDate.parse(f.value())).findFirst().orElse(today);
        var rules = rules(filed);
        var costs = rules(today).get("settlement_costs");
        CourtCalendar calendar = calendar(c.courtId());
        StringBuilder all = new StringBuilder(c.courtId()).append('|').append(open);
        facts.forEach(f -> all.append('|').append(f.fieldId()).append(':').append(f.version()));
        rules.values().stream().map(r -> r.id().toString()).sorted().forEach(r -> all.append('|').append(r));
        all.append('|').append(costs.id()).append('|').append(calendar.weeks()).append('|').append(new java.util.TreeMap<>(calendar.days()));
        return new Input(facts, rules, costs, calendar, open, FileVault.sha256(all.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** The newest version of each rule in force on a day. */
    Map<String, Checklist.Rule> rules(LocalDate on) {
        Map<String, Checklist.Rule> map = new LinkedHashMap<>();
        for (RuleRow r : db.sql("SELECT DISTINCT ON (rule_key) id, rule_key, version, value::text AS value FROM legal_rule WHERE replaced_by IS NULL AND rule_key NOT LIKE 'court_week.%' AND effective_from <= :d AND (effective_to IS NULL OR effective_to >= :d) ORDER BY rule_key, version DESC").param("d", on).query(RuleRow.class).list())
            map.put(r.ruleKey(), new Checklist.Rule(r.id(), r.ruleKey(), json.readTree(r.value())));
        for (String need : Checklist.NEEDS) if (!map.containsKey(need)) throw Problem.bad("The rule tables do not cover " + on + ". Check the filing date.");
        return map;
    }

    CourtCalendar calendar(String court) {
        List<CourtCalendar.Week> weeks = new ArrayList<>();
        for (WeekRow w : db.sql("SELECT DISTINCT ON (effective_from) effective_from, effective_to, value::text AS value FROM legal_rule WHERE rule_key = ? AND replaced_by IS NULL ORDER BY effective_from, version DESC").param("court_week." + court).query(WeekRow.class).list()) {
            Set<Integer> saturdays = new HashSet<>();
            for (JsonNode n : json.readTree(w.value()).get("closed_saturdays")) saturdays.add(n.asInt());
            weeks.add(new CourtCalendar.Week(w.effectiveFrom(), w.effectiveTo(), saturdays));
        }
        Map<LocalDate, CourtCalendar.Day> days = new HashMap<>();
        for (HolidayRow h : db.sql("SELECT day, name, open FROM holiday WHERE court_id = ?").param(court).query(HolidayRow.class).list()) days.put(h.day(), new CourtCalendar.Day(h.name(), h.open()));
        return new CourtCalendar(weeks, days);
    }

    private CaseKey find(String reference) {
        return db.sql("SELECT c.id, c.reference, c.title, c.court_id, t.name AS court_name FROM case_file c JOIN court t ON t.id = c.court_id WHERE c.reference = ?").param(reference).query(CaseKey.class).optional().orElseThrow(() -> Problem.missing("Case"));
    }
}
