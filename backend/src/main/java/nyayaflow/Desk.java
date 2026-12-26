package nyayaflow;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The judge's desk: where a case stands, what the judge does with it, and the trace of every agent and every human entry. */
@RestController
@RequestMapping("/api/cases/{reference}")
class Desk {
    record ActionRow(int version, String action, String instructions, Integer round, Integer draftVersion, String judge, String at) {}
    record RoundRow(int version, String startedBy, String startedAt, String askedFor, boolean ready) {}
    record FactRow(UUID fieldId, UUID documentId, String docType, String paper, String label, String dataType, int item, String value) {}
    record SentenceRow(UUID id, int version, int months, BigDecimal fine, BigDecimal compensation, String terms, String reason, String judge, String recordedAt) {}
    record View(Checks.CaseKey file, String state, List<ActionRow> actions, List<RoundRow> rounds, List<FactRow> facts, List<Argue.Event> chronology, SentenceRow sentence, String cannotRestart, int waiting) {}
    record NewAction(String action, String text, Integer draftVersion, int afterVersion) {}
    record NewSentence(int months, BigDecimal fine, BigDecimal compensation, String terms, String reason, int afterVersion) {}
    record RunRow(UUID id, Integer round, String stage, String side, UUID documentId, String documentName, String agent, String model, String status, String error, String agentRef, String promptSha256, String inputSha256, String outputSha256,
        String createdAt, String finishedAt, String startedBy, String given, String opened, String used) {}
    record PersonRow(String at, String who, String what, String detail) {}
    record Trace(List<RunRow> runs, List<PersonRow> people) {}
    record RunDetail(UUID id, String prompt, @JsonRawValue String output, boolean withheld) {}

    private final JdbcClient db;
    private final Checks checks;
    private final Argue argue;
    private final Review review;
    private final AuditLog audit;

    Desk(JdbcClient db, Checks checks, Argue argue, Review review, AuditLog audit) { this.db = db; this.checks = checks; this.argue = argue; this.review = review; this.audit = audit; }

    @GetMapping("/desk") @Transactional(readOnly = true)
    View view(@PathVariable String reference) {
        var v = checks.view(reference);
        UUID id = v.file().id();
        var facts = argue.facts(id);
        var round = argue.latest(id);
        var d = round == null ? null : review.decision(round.id());
        var rounds = db.sql("""
            SELECT r.version, u.display_name AS started_by, r.started_at::text AS started_at, r.asked_for, EXISTS (SELECT FROM agent_run a WHERE a.round_id = r.id AND a.stage = 'CRITIC' AND a.status = 'IMPORTED') AS ready
            FROM argument_round r JOIN app_user u ON u.id = r.started_by WHERE r.case_id = ? ORDER BY r.version DESC""").param(id).query(RoundRow.class).list();
        int waiting = db.sql("SELECT count(*) FROM agent_run WHERE case_id = ? AND status = 'PREPARED'").param(id).query(Integer.class).single();
        return new View(v.file(), argue.state(id), actions(id), rounds, facts.stream().map(f -> new FactRow(f.fieldId(), f.documentId(), f.docType(), Argue.paper(f), f.label(), f.dataType(), f.item(), f.value())).toList(), Argue.chronology(facts), d == null ? null : sentence(d.id()), argue.notReady(v), waiting);
    }
    private List<ActionRow> actions(UUID caseId) {
        return db.sql("SELECT a.version, a.action, a.instructions, r.version AS round, a.draft_version, u.display_name AS judge, a.at::text AS at FROM case_action a JOIN app_user u ON u.id = a.judge_id LEFT JOIN argument_round r ON r.id = a.round_id WHERE a.case_id = ? ORDER BY a.version DESC").param(caseId).query(ActionRow.class).list();
    }
    SentenceRow sentence(UUID decision) {
        return db.sql("SELECT s.id, s.version, s.months, s.fine, s.compensation, s.terms, s.reason, u.display_name AS judge, s.recorded_at::text AS recorded_at FROM sentence s JOIN app_user u ON u.id = s.judge_id WHERE s.decision_id = ? ORDER BY s.version DESC LIMIT 1").param(decision).query(SentenceRow.class).optional().orElse(null);
    }

    // ---- what the judge does with the case ----

    private static final Map<String, String> ASK = Map.of("FRESH_EVALUATION", "Say what the agents should look at.", "HUMAN_HEARING", "Say what the hearing is for.", "MORE_EVIDENCE", "Say what evidence is needed.", "REOPEN", "Say why the case is reopened.");

    @PostMapping("/actions") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void act(@PathVariable String reference, @RequestBody NewAction n, @AuthenticationPrincipal Security.User u) {
        var v = checks.view(reference);
        UUID id = v.file().id();
        argue.lock(id);
        if (n.action() == null || !n.action().equals("ACCEPT") && !ASK.containsKey(n.action())) throw Problem.bad("Choose an action.");
        String text = n.text() == null || n.text().isBlank() ? null : n.text().strip(), state = argue.state(id);
        if (text == null && !n.action().equals("ACCEPT")) throw Problem.bad(ASK.get(n.action()));
        if (text != null && text.length() > 3000) throw Problem.bad("Keep it under 3,000 characters.");
        int version = db.sql("SELECT coalesce(max(version), 0) FROM case_action WHERE case_id = ?").param(id).query(Integer.class).single();
        if (version != n.afterVersion()) throw Problem.conflict("Someone has acted on this case since you opened the page. Reload it.");
        if (n.action().equals("REOPEN") && state.equals("OPEN")) throw Problem.conflict("This case is already open.");
        if (!n.action().equals("REOPEN")) argue.mustBeOpen(id);
        switch (n.action()) {
            case "ACCEPT" -> ready(v, n.draftVersion());
            case "FRESH_EVALUATION" -> {
                if (ClaimCheck.aboutAPerson(text)) throw Problem.bad("Leave out remarks on anyone's honesty, character or future conduct. The agents may not weigh those.");
                String why = argue.notReady(v);
                if (why != null) throw Problem.conflict(why);
            }
            default -> { }
        }
        db.sql("INSERT INTO case_action (case_id, action, instructions, judge_id, draft_version, draft_sha256) VALUES (?,?,?,?,?,CASE WHEN ? = 'ACCEPT' THEN 'x' END)").params(id, n.action(), text, u.id(), n.action().equals("ACCEPT") ? n.draftVersion() : null, n.action()).update();
        audit.add(u.username(), "CASE_" + n.action(), "case", id, Argue.map("case", reference, "version", version + 1, "text", text, "draft_version", n.action().equals("ACCEPT") ? n.draftVersion() : null,
            "draft_sha256", db.sql("SELECT draft_sha256 FROM case_action WHERE case_id = ? ORDER BY version DESC LIMIT 1").param(id).query(String.class).optional().orElse(null)));
        if (n.action().equals("FRESH_EVALUATION")) argue.begin(v, text, u);
    }

    /** Accepting takes one complete, current draft, and it must be the one on the judge's screen. */
    private void ready(Checks.View v, Integer seen) {
        var d = review.draft(v.file().reference(), null);
        if (seen == null || d.version() != seen) throw Problem.conflict("The draft has changed since you opened the page. Read the newest version first.");
        if (d.order() == null) throw Problem.conflict("The draft order is not complete yet.");
        if (!d.current()) throw Problem.conflict("This draft is out of date. A fact, finding or decision has changed since.");
        var decision = review.decision(argue.latest(v.file().id()).id());
        if (decision.outcome().equals("CONVICT") && sentence(decision.id()) == null) throw Problem.conflict("Record the sentence first.");
        if (db.sql("SELECT count(*) FROM agent_run WHERE case_id = ? AND status = 'PREPARED'").param(v.file().id()).query(Integer.class).single() > 0) throw Problem.conflict("Agents still have work waiting on this case.");
    }

    @PostMapping("/sentence") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void sentence(@PathVariable String reference, @RequestBody NewSentence n, @AuthenticationPrincipal Security.User u) {
        var v = checks.view(reference);
        var round = review.open(v);
        var d = review.decision(round.id());
        if (d == null || !d.stands() || !d.outcome().equals("CONVICT")) throw Problem.conflict("A sentence needs a conviction that still stands.");
        String reason = Review.need(n.reason(), "Give your reason."), terms = n.terms() == null || n.terms().isBlank() ? null : Review.need(n.terms(), "");
        BigDecimal fine = n.fine() == null ? BigDecimal.ZERO : n.fine(), comp = n.compensation() == null ? BigDecimal.ZERO : n.compensation();
        if (n.months() < 0 || fine.signum() < 0 || comp.signum() < 0) throw Problem.bad("Amounts can't be negative.");
        if (n.months() == 0 && fine.signum() == 0 && comp.signum() == 0 && terms == null) throw Problem.bad("Enter the sentence.");
        String wrong = review.overLimit(round, n.months(), fine, comp);
        if (wrong != null) throw Problem.bad(Character.toUpperCase(wrong.charAt(0)) + wrong.substring(1) + ".");
        var old = sentence(d.id());
        int version = old == null ? 0 : old.version();
        if (version != n.afterVersion()) throw Problem.conflict("The sentence was changed since you opened the page. Reload it.");
        UUID id = db.sql("INSERT INTO sentence (decision_id, version, months, fine, compensation, terms, reason, judge_id) VALUES (?,?,?,?,?,?,?,?) RETURNING id").params(d.id(), version + 1, n.months(), fine, comp, terms, reason, u.id()).query(UUID.class).single();
        audit.add(u.username(), "SENTENCE_RECORDED", "sentence", id, Argue.map("case", reference, "version", version + 1, "months", n.months(), "fine", fine, "compensation", comp, "sha256", FileVault.sha256((terms + "\n" + reason).getBytes())));
        review.snapshot(round, "The judge recorded the sentence", u.username());
    }

    // ---- the trace ----

    @GetMapping("/trace") @Transactional(readOnly = true)
    Trace trace(@PathVariable String reference) {
        UUID id = checks.view(reference).file().id();
        var runs = db.sql("""
            SELECT a.id, r.version AS round, coalesce(a.stage, 'EXTRACT') AS stage, a.side, a.document_id, d.original_name AS document_name, a.agent, a.requested_model AS model, a.status, a.error, a.agent_ref, a.prompt_sha256, a.input_sha256, a.output_sha256,
              a.created_at::text AS created_at, a.finished_at::text AS finished_at, u.display_name AS started_by, array_to_string(a.files_given, ', ') AS given, a.files_opened AS opened,
              (SELECT string_agg(coalesce(o.side || ' ', '') || o.stage, ',' ORDER BY o.created_at) FROM run_input n JOIN agent_run o ON o.id = n.uses_run_id WHERE n.run_id = a.id) AS used
            FROM agent_run a JOIN app_user u ON u.id = a.created_by LEFT JOIN argument_round r ON r.id = a.round_id LEFT JOIN document d ON d.id = a.document_id WHERE a.case_id = ? ORDER BY a.created_at, a.id""").param(id).query(RunRow.class).list()
            .stream().map(r -> r.opened() == null ? r : new RunRow(r.id(), r.round(), r.stage(), r.side(), r.documentId(), r.documentName(), r.agent(), r.model(), r.status(), r.error(), r.agentRef(), r.promptSha256(), r.inputSha256(), r.outputSha256(), r.createdAt(), r.finishedAt(), r.startedBy(), r.given(), String.join(", ", Argue.opened(r.opened())), r.used())).toList();
        var people = db.sql("""
            SELECT t.at::text AS at, u.display_name AS who, t.what, t.detail FROM (
              SELECT started_at AS at, started_by AS person, 'Started round ' || version AS what, asked_for AS detail FROM argument_round WHERE case_id = :c
              UNION ALL SELECT run_at, run_by, 'Ran the checklist, version ' || version, NULL FROM check_run WHERE case_id = :c
              UNION ALL SELECT f.recorded_at, f.judge_id, 'Finding on issue ' || i.issue_no || ', round ' || r.version || ', version ' || f.version, coalesce(f.answer || ': ', '') || f.finding || ' Reason: ' || f.reason FROM finding f JOIN issue i ON i.id = f.issue_id JOIN argument_round r ON r.id = i.round_id WHERE i.case_id = :c
              UNION ALL SELECT d.recorded_at, d.judge_id, 'Decision, round ' || r.version || ', version ' || d.version, d.outcome || '. Reason: ' || d.reason FROM case_decision d JOIN argument_round r ON r.id = d.round_id WHERE r.case_id = :c
              UNION ALL SELECT s.recorded_at, s.judge_id, 'Sentence, version ' || s.version, 'Months: ' || s.months || '. Fine: ' || s.fine || '. Compensation: ' || s.compensation || '. ' || coalesce(s.terms || '. ', '') || 'Reason: ' || s.reason FROM sentence s JOIN case_decision d ON d.id = s.decision_id JOIN argument_round r ON r.id = d.round_id WHERE r.case_id = :c
              UNION ALL SELECT s.at, s.person, 'Unblocked point ' || k.label, s.reason FROM support_resolution s JOIN claim k ON k.id = s.claim_id LEFT JOIN argument a ON a.id = k.argument_id LEFT JOIN analysis n ON n.id = k.analysis_id JOIN issue i ON i.id = coalesce(a.issue_id, n.issue_id) WHERE i.case_id = :c
              UNION ALL SELECT max(c.confirmed_at), c.confirmed_by, 'Decided ' || count(*) || ' details on ' || d.original_name, NULL FROM field_confirmation c JOIN extracted_field f ON f.id = c.field_id JOIN document d ON d.id = f.document_id WHERE d.case_id = :c GROUP BY c.confirmed_by, d.id, d.original_name
              UNION ALL SELECT at, judge_id, CASE action WHEN 'ACCEPT' THEN 'Accepted draft version ' || draft_version WHEN 'FRESH_EVALUATION' THEN 'Asked for a fresh evaluation' WHEN 'HUMAN_HEARING' THEN 'Called a hearing' WHEN 'MORE_EVIDENCE' THEN 'Asked for more evidence' ELSE 'Reopened the case' END, instructions FROM case_action WHERE case_id = :c
            ) t JOIN app_user u ON u.id = t.person ORDER BY t.at""").param("c", id).query(PersonRow.class).list();
        return new Trace(runs, people);
    }

    /** What one agent was told and what it answered, in full. */
    @GetMapping("/trace/{run}") @Transactional(readOnly = true)
    RunDetail run(@PathVariable String reference, @PathVariable UUID run) {
        UUID id = checks.view(reference).file().id();
        record Row(String stage, String prompt, String output) {}
        Row r = db.sql("SELECT a.stage, p.content AS prompt, a.output::text AS output FROM agent_run a JOIN prompt_version p ON p.sha256 = a.prompt_sha256 WHERE a.id = ? AND a.case_id = ?").params(run, id).query(Row.class).optional().orElseThrow(() -> Problem.missing("Run"));
        // Where a court hides the proposed view until the judge has decided, it must not show through here either.
        boolean hide = r.stage() != null && List.of("ANALYSIS", "ANALYSIS_CHECK", "CRITIC").contains(r.stage()) && review.stillHidden(id);
        return new RunDetail(run, r.prompt(), hide ? null : r.output(), hide);
    }
}
