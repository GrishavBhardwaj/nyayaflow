package nyayaflow;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What follows the arguments: the source check, the neutral analysis, the critic, the judge's findings and the draft order.
 * The draft is put together by code from points whose sources passed. Findings go in only as the judge wrote them.
 */
@RestController
@RequestMapping("/api/cases/{reference}")
class Review {
    static final Map<String, String> OUTCOMES = Map.of(
        "CONVICT", "The accused is convicted of the offence under section 138 of the Negotiable Instruments Act, 1881.",
        "ACQUIT", "The accused is acquitted of the offence under section 138 of the Negotiable Instruments Act, 1881.",
        "DISMISS", "The complaint is dismissed.", "PROCEED", "The case will go on. No final order is made.");

    record FindingRow(UUID id, UUID issueId, int version, String response, String answer, String finding, String reason, String judge, String recordedAt) {}
    record DecisionRow(UUID id, int version, String outcome, String reason, String judge, String recordedAt, boolean stands) {}
    record AnalysisRow(UUID id, UUID issueId, String answer, @JsonRawValue String openQuestions) {}
    record NoteRow(UUID id, String kind, Integer issueNo, String claim, UUID claimId, String defence, String text, @JsonRawValue String refs) {}
    record CheckRow(String kind, String key, boolean ok, String reason) {}
    record PartRow(UUID id, String kind, UUID issueId, @JsonRawValue String content) {}
    record View(Checks.CaseKey file, int version, int newest, boolean stale, boolean ready, int waiting, boolean viewShown, boolean canContinue, List<Argue.IssueRow> issues, List<AnalysisRow> analysis, List<Argue.ClaimView> claims, List<Argue.CiteView> citations,
        List<NoteRow> notes, List<CheckRow> checks, List<FindingRow> findings, DecisionRow decision, String orderStep, Map<String, String> defenceNames) {}
    record NewFinding(UUID issueId, String response, String answer, String finding, String reason, int afterVersion) {}
    record NewDecision(String outcome, String reason, int afterVersion) {}
    record Reason(String reason) {}
    record DraftRow(int version, String madeBecause, String createdAt, boolean hasFindings, boolean hasOrder) {}
    record Draft(Checks.CaseKey file, List<DraftRow> versions, int version, String label, boolean current, @JsonRawValue String body, @JsonRawValue String findings, @JsonRawValue String order) {}
    private record Limits(BigDecimal total, int maxMonths, BigDecimal maxFine, List<String> notes) {}

    private final JdbcClient db;
    private final Checks checks;
    private final Argue argue;
    private final AuditLog audit;
    private final ObjectMapper json;

    Review(JdbcClient db, Checks checks, @Lazy Argue argue, AuditLog audit, ObjectMapper json) { this.db = db; this.checks = checks; this.argue = argue; this.audit = audit; this.json = json; }

    // ---- what goes into a job folder ----

    private static Map<String, Object> map(Object... kv) { return Argue.map(kv); }
    private static String side(Argue.ArgumentView a) { return a.side(); }

    /** Fills work.json and picks the law for one of the neutral steps. */
    void material(Argue.Round round, String stage, String side, List<Argue.Run> runs, UUID decision, Map<String, Argue.Ref> refs, Map<String, UUID> passages, Map<String, String> files, List<UUID> uses) {
        Map<String, UUID> law = new LinkedHashMap<>(); // every label either team was given
        for (Argue.Run r : runs) if (r.status().equals("IMPORTED") && List.of("LEAD", "REBUTTAL").contains(r.stage())) argue.lawOf(r).forEach(law::putIfAbsent);
        for (Argue.Run r : runs) if (r.status().equals("IMPORTED") && (List.of("LEAD", "REBUTTAL").contains(r.stage()) && (!stage.equals("SUPPORT") || r.side().equals(side) || r.stage().equals("LEAD")) && !stage.endsWith("_CHECK")
            || List.of("ANALYSIS", "CRITIC").contains(stage) && r.stage().equals("SUPPORT") || r.stage().equals("ANALYSIS") && !stage.equals("ORDER_CHECK") || stage.equals("CRITIC") && r.stage().equals("ANALYSIS_CHECK")
            || stage.equals("ORDER_CHECK") && r.stage().equals("ORDER") && Objects.equals(r.decisionId(), decision))) uses.add(r.id());
        Map<UUID, String> names = new LinkedHashMap<>();
        refs.forEach((k, r) -> names.put(r.id(), k));
        if (stage.startsWith("ORDER")) {
            for (FindingRow f : latest(findings(round.id()))) { String j = "J" + issueNo(round, f.issueId()); refs.put(j, new Argue.Ref("FINDING", f.id())); names.put(f.id(), j); }
            lawForOrder(round, decision).forEach(law::putIfAbsent);
        }
        law.forEach((k, v) -> names.putIfAbsent(v, k));
        Set<UUID> cited = new HashSet<>();
        Map<String, Object> work;
        switch (stage) {
            case "SUPPORT", "ANALYSIS_CHECK", "ORDER_CHECK" -> {
                var claims = toCheck(round, stage, side, decision);
                var cites = argue.cites(round.id());
                Map<UUID, Argue.ClaimView> all = argue.claims(round.id()).stream().collect(Collectors.toMap(Argue.ClaimView::id, c -> c));
                List<Object> rows = new ArrayList<>();
                for (var c : claims) {
                    var mine = cites.stream().filter(k -> k.claimId().equals(c.id())).toList();
                    mine.stream().filter(k -> k.kind().equals("LAW")).forEach(k -> cited.add(k.targetId()));
                    var row = map("claim", c.label(), "part", c.part() == null ? null : partName(c.part()), "text", c.text(), "cites", mine.stream().map(k -> map("ref", names.get(k.targetId()), k.kind().equals("LAW") ? "quote" : "says", k.quote())).toList());
                    var answers = db.sql("SELECT answers_claim FROM claim_answer WHERE claim_id = ?").param(c.id()).query(UUID.class).list().stream().map(all::get).filter(Objects::nonNull).map(Argue.ClaimView::text).toList();
                    if (!answers.isEmpty() && c.argumentId() != null) row.put("answers_the_other_sides_points", answers);
                    rows.add(row);
                }
                work = map("claims", rows);
            }
            case "ANALYSIS" -> work = map("issues", points(round, names, refs, cited, false), "defences", defenceRows(round));
            case "CRITIC" -> work = map("issues", points(round, names, refs, cited, true), "defences", defenceRows(round), "analysis", analysisFor(round, names, refs, cited, true));
            default -> {
                DecisionRow d = decision(round.id());
                work = map("findings", latest(findings(round.id())).stream().map(f -> map("ref", names.get(f.id()), "issue", issueNo(round, f.issueId()), "answer", f.answer(), "finding", f.finding(), "reason", f.reason())).toList(),
                    "decision", map("outcome", OUTCOMES.get(d.outcome()), "reason", d.reason()), "issues", points(round, names, refs, cited, false), "analysis", analysisFor(round, names, refs, cited, false));
                if (d.outcome().equals("CONVICT")) { Limits l = limits(round); work.put("limits", map("cheque_total", l.total() == null ? null : Checklist.rupees(l.total()), "most_months", l.maxMonths(), "largest_fine", l.maxFine() == null ? null : Checklist.rupees(l.maxFine()), "notes", l.notes())); }
            }
        }
        files.put("work.json", argue.pretty(work));
        if (List.of("ANALYSIS", "CRITIC", "ORDER").contains(stage)) { argue.coreLaw(round).forEach(cited::add); if (stage.equals("ORDER")) lawForOrder(round, decision).values().forEach(cited::add); }
        law.forEach((k, v) -> { if (cited.contains(v) && !passages.containsValue(v)) passages.put(k, v); });
        argue.baseLaw(round).forEach((k, v) -> { if (cited.contains(v) && !passages.containsValue(v)) passages.put(k, v); });
        if (stage.equals("ORDER_CHECK")) refs.keySet().removeIf(k -> k.startsWith("CA") || k.startsWith("AA"));
    }
    private static String partName(String p) { return switch (p) { case "FOR_COMPLAINANT" -> "point for the complainant"; case "FOR_ACCUSED" -> "point for the accused"; case "LAW" -> "the law"; case "VIEW" -> "reason for the proposed view"; case "FACTS" -> "facts"; case "REASONS" -> "reasons for the judge's finding"; case "DIRECTIONS" -> "directions"; case "OPTION_FOR" -> "point for a sentence option"; default -> "point against a sentence option"; }; }
    private List<Object> defenceRows(Argue.Round r) { return new ArrayList<>(argue.defenceRows(r.id()).stream().map(d -> map("key", d.key(), "side", d.side(), "status", d.status(), "reason", d.reason())).toList()); }
    private int issueNo(Argue.Round r, UUID issue) { return argue.issues(r.id()).stream().filter(i -> i.id().equals(issue)).findFirst().orElseThrow().issueNo(); }

    private List<Map<String, Object>> citesOf(List<Argue.CiteView> cites, Argue.ClaimView c, Map<UUID, String> names, Set<UUID> cited) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (var k : cites) if (k.claimId().equals(c.id()) && k.kind() != null) { if (k.kind().equals("LAW")) cited.add(k.targetId()); out.add(map("ref", names.getOrDefault(k.targetId(), k.label()), "quote", k.kind().equals("LAW") ? k.quote() : null)); }
        return out;
    }
    private static List<String> faults(List<Argue.CiteView> cites, Argue.ClaimView c) {
        List<String> out = new ArrayList<>();
        for (var k : cites) if (k.claimId().equals(c.id())) { if (!k.ok()) out.add(k.problem()); else if ("NO".equals(k.supports())) out.add(k.label() + ": " + k.supportNote()); }
        if ("NO".equals(c.whole())) out.add(c.wholeNote());
        return out;
    }

    /** Both sides' points, issue by issue. Points that failed a check are left out, or marked when the critic reads them. */
    private List<Object> points(Argue.Round round, Map<UUID, String> names, Map<String, Argue.Ref> refs, Set<UUID> cited, boolean withBlocked) {
        var claims = argue.claims(round.id()); var cites = argue.cites(round.id()); var args = argue.arguments(round.id());
        List<Object> out = new ArrayList<>();
        for (var i : argue.issues(round.id())) {
            var row = map("issue", i.issueNo());
            for (String side : Argue.SIDES) {
                List<Object> list = new ArrayList<>(); int left = 0;
                for (var a : args) if (a.issueId().equals(i.id()) && side(a).equals(side)) for (var c : claims) if (a.id().equals(c.argumentId())) {
                    if (c.blocked() && !withBlocked) { left++; continue; }
                    String label = side.charAt(0) + c.label();
                    refs.put(label, new Argue.Ref("CLAIM", c.id()));
                    var p = map("label", label, "point", c.text(), "defence", c.defence(), "answers", c.answers() == null ? null : Arrays.stream(c.answers().split(", ")).map(x -> Argue.other(side).charAt(0) + x).toList(), "cites", citesOf(cites, c, names, cited));
                    if (c.blocked()) p.put("blocked", faults(cites, c));
                    list.add(p);
                }
                row.put(side.toLowerCase(), map("stance", args.stream().filter(a -> a.issueId().equals(i.id()) && side(a).equals(side) && !a.rebuttal()).map(Argue.ArgumentView::stance).findFirst().orElse("ARGUES"), "points", list, "points_left_out", withBlocked ? null : left));
            }
            out.add(row);
        }
        return out;
    }

    private List<Object> analysisFor(Argue.Round round, Map<UUID, String> names, Map<String, Argue.Ref> refs, Set<UUID> cited, boolean forCritic) {
        var claims = argue.claims(round.id()); var cites = argue.cites(round.id());
        List<Object> out = new ArrayList<>();
        for (var n : analysis(round.id())) {
            var row = map("issue", issueNo(round, n.issueId()));
            if (forCritic) row.put("proposed_answer", n.answer());
            for (String part : List.of("FOR_COMPLAINANT", "FOR_ACCUSED", "LAW", "VIEW")) {
                if (part.equals("VIEW") && !forCritic) continue; // the judge has decided: the proposed view no longer counts
                row.put(part.toLowerCase(), claims.stream().filter(c -> n.id().equals(c.homeId()) && c.part().equals(part) && (forCritic || !c.blocked())).map(c -> {
                    if (forCritic) refs.put(c.label(), new Argue.Ref("CLAIM", c.id()));
                    var p = map("label", forCritic ? c.label() : null, "point", c.text(), "uses", c.answers(), "cites", citesOf(cites, c, names, cited));
                    if (c.blocked()) p.put("blocked", faults(cites, c));
                    return p;
                }).toList());
            }
            row.put("open_questions", json.readTree(n.openQuestions()));
            out.add(row);
        }
        return out;
    }

    private Map<String, UUID> lawForOrder(Argue.Round round, UUID decision) {
        String outcome = db.sql("SELECT outcome FROM case_decision WHERE id = ?").param(decision).query(String.class).single();
        JsonNode r = argue.orderRules().get(outcome);
        Map<String, UUID> m = new LinkedHashMap<>();
        for (String part : List.of("both", oldCode(round) ? "old" : "new")) for (JsonNode p : r.get(part)) m.put("LS" + (m.size() + 1), argue.passage(p.asString()));
        return m;
    }
    private boolean oldCode(Argue.Round round) {
        for (JsonNode a : json.readTree(db.sql("SELECT coalesce(applicable, '[]')::text FROM check_run WHERE id = ?").param(round.checkRunId()).query(String.class).single())) if (a.get("key").asString().equals("procedure_law")) return a.get("answer").asString().contains("CrPC");
        return false;
    }

    /** The most a court may impose, from the sourced rules and the confirmed cheque amounts. */
    private Limits limits(Argue.Round round) {
        BigDecimal total = null;
        for (JsonNode s : json.readTree(db.sql("SELECT coalesce(settlement, '[]')::text FROM check_run WHERE id = ?").param(round.checkRunId()).query(String.class).single())) if (s.get("percent").decimalValue().signum() == 0) total = s.get("total").decimalValue();
        JsonNode most = rule("sentence_limits"), summary = rule("summary_trial_limit");
        boolean company = argue.results(round.checkRunId()).stream().anyMatch(r -> r.checkKey().equals("company"));
        List<String> notes = new ArrayList<>();
        notes.add(company ? "The accused is a company, so no jail term is offered. The library has no ruling on this yet: a lawyer should confirm it." : "After a summary trial the most is " + summary.get("max_months").asInt() + " months in jail.");
        notes.add("Compensation comes out of the fine. Where no fine is imposed, the court may order compensation by itself.");
        if (total == null) notes.add("The papers don't agree on the cheque amount, so no fine or compensation can be worked out.");
        return new Limits(total, company ? 0 : most.get("max_months").asInt(), total == null ? null : total.multiply(most.get("max_fine_times").decimalValue()), notes);
    }
    /** What is wrong with a sentence, or null when the law allows it. */
    String overLimit(Argue.Round round, int months, BigDecimal fine, BigDecimal comp) {
        Limits l = limits(round);
        if (months > l.maxMonths()) return l.maxMonths() == 0 ? "a company can't be sent to jail" : "the most is " + l.maxMonths() + " months";
        if (l.maxFine() == null) return fine.signum() + comp.signum() > 0 ? "the cheque amount is not settled, so no fine or compensation can be checked" : null;
        if (fine.compareTo(l.maxFine()) > 0) return "the largest fine is " + Checklist.rupees(l.maxFine());
        if (comp.compareTo(fine.signum() > 0 ? fine : l.maxFine()) > 0) return fine.signum() > 0 ? "compensation comes out of the fine, so it cannot be more than the fine" : "compensation is over twice the cheque amount";
        return null;
    }
    /** The judge's own sentence, for the draft. */
    private java.util.Optional<Map<String, Object>> passed(UUID decision) {
        return db.sql("SELECT s.id, s.version, s.months, s.fine, s.compensation, s.terms, s.reason, u.display_name AS judge, s.recorded_at::text AS recorded_at FROM sentence s JOIN app_user u ON u.id = s.judge_id WHERE s.decision_id = ? ORDER BY s.version DESC LIMIT 1").param(decision).query(Desk.SentenceRow.class).optional()
            .map(s -> map("id", s.id(), "months", s.months(), "fine", s.fine(), "compensation", s.compensation(), "terms", s.terms(), "reason", s.reason(), "judge", s.judge()));
    }
    private JsonNode rule(String key) { return json.readTree(db.sql("SELECT value::text FROM legal_rule WHERE rule_key = ? AND replaced_by IS NULL ORDER BY version DESC LIMIT 1").param(key).query(String.class).single()); }

    static final String OPTIONS_CONVICT = """
        the judge has decided to convict, so give 2 to 4 clearly different options for sentence and compensation.
           Stay within `limits` in `work.json`. `months` is jail, `fine` and `compensation` are whole rupees, 0 for none. Compensation comes out of the fine,
           so it may not be more than the fine, unless the fine is 0. `for` and `against` give 1 to 3 claims each, resting on the law you were given and on
           this offence: the amount, what was paid, how long it is unpaid. Never rest one on anyone's character, record, means, or what they may
           do in future. State the option's own figures only in `title` and the number fields. Do not recommend one.""";

    // ---- answers ----

    /** The claims a source check must deal with: every one whose sources exist and are quoted exactly. */
    private List<Argue.ClaimView> toCheck(Argue.Round round, String stage, String side, UUID decision) {
        var cites = argue.cites(round.id());
        Set<UUID> homes = switch (stage) {
            case "SUPPORT" -> argue.arguments(round.id()).stream().filter(a -> a.side().equals(side)).map(Argue.ArgumentView::id).collect(Collectors.toSet());
            case "ANALYSIS_CHECK" -> analysis(round.id()).stream().map(AnalysisRow::id).collect(Collectors.toSet());
            default -> parts(decision).stream().map(PartRow::id).collect(Collectors.toSet());
        };
        return argue.claims(round.id()).stream().filter(c -> homes.contains(c.homeId())).filter(c -> { var k = cites.stream().filter(x -> x.claimId().equals(c.id())).toList(); return !k.isEmpty() && k.stream().allMatch(Argue.CiteView::ok); }).toList();
    }

    void store(Argue.Round round, Argue.Run run, JsonNode a, Map<String, Argue.Ref> refs) throws Argue.Rejected {
        switch (run.stage()) {
            case "SUPPORT", "ANALYSIS_CHECK" -> storeSupport(round, run, a, refs);
            case "ANALYSIS" -> storeAnalysis(round, run, a, refs);
            case "CRITIC" -> { storeCritic(round, run, a, refs); snapshot(round, "The analysis was finished", "system"); }
            case "ORDER" -> storeOrder(round, run, a, refs);
            default -> { storeSupport(round, run, a, refs); snapshot(round, "The draft order was written", "system"); }
        }
    }

    private void storeSupport(Argue.Round round, Argue.Run run, JsonNode a, Map<String, Argue.Ref> refs) throws Argue.Rejected {
        Map<String, Argue.ClaimView> want = toCheck(round, run.stage(), run.side(), run.decisionId()).stream().collect(Collectors.toMap(Argue.ClaimView::label, c -> c, (x, y) -> x, LinkedHashMap::new));
        Map<UUID, List<Argue.CiteView>> cites = argue.cites(round.id()).stream().collect(Collectors.groupingBy(Argue.CiteView::claimId));
        Set<String> seen = new HashSet<>();
        for (JsonNode v : a.get("claims")) {
            String label = v.get("claim").asString();
            var c = want.get(label);
            if (c == null || !seen.add(label)) throw new Argue.Rejected("Claim " + label + " was not in the list, or is answered twice");
            Map<UUID, JsonNode> by = new LinkedHashMap<>();
            for (JsonNode k : v.get("cites")) {
                var r = refs.get(k.get("ref").asString());
                if (r == null || by.put(r.id(), k) != null) throw new Argue.Rejected("Claim " + label + ": " + k.get("ref").asString() + " is unknown or given twice");
                if (!k.get("supports").asBoolean() && k.get("reason").asString().isBlank()) throw new Argue.Rejected("Claim " + label + ": say why " + k.get("ref").asString() + " does not support it");
            }
            var mine = cites.get(c.id());
            if (!by.keySet().equals(mine.stream().map(Argue.CiteView::targetId).collect(Collectors.toSet()))) throw new Argue.Rejected("Claim " + label + " must be checked against each of its own sources, and no others");
            boolean whole = v.get("whole").asBoolean(), all = whole;
            if (!whole && v.get("reason").asString().isBlank()) throw new Argue.Rejected("Claim " + label + ": say why its sources do not carry it");
            for (var k : mine) {
                JsonNode x = by.get(k.targetId());
                boolean yes = x.get("supports").asBoolean();
                all &= yes;
                db.sql("UPDATE citation SET supports = ?, support_note = ? WHERE id = ?").params(yes ? "YES" : "NO", yes ? null : x.get("reason").asString(), k.id()).update();
            }
            db.sql("UPDATE claim SET whole = ?, whole_note = ?, blocked = ? WHERE id = ?").params(whole ? "YES" : "NO", whole ? null : v.get("reason").asString(), !all, c.id()).update();
        }
        if (!seen.equals(want.keySet())) throw new Argue.Rejected("Not checked: " + want.keySet().stream().filter(k -> !seen.contains(k)).toList());
    }

    private void uses(UUID claim, JsonNode c, Map<String, Argue.Ref> refs) throws Argue.Rejected {
        Set<UUID> to = new LinkedHashSet<>();
        for (JsonNode u : c.get("uses")) { var r = refs.get(u.asString()); if (r == null || !r.kind().equals("CLAIM")) throw new Argue.Rejected("There is no point " + u.asString()); to.add(r.id()); }
        for (UUID t : to) db.sql("INSERT INTO claim_answer (claim_id, answers_claim) VALUES (?,?)").params(claim, t).update();
    }

    private void storeAnalysis(Argue.Round round, Argue.Run run, JsonNode a, Map<String, Argue.Ref> refs) throws Argue.Rejected {
        argue.sameIssues(round, a);
        Map<Integer, UUID> issues = argue.issues(round.id()).stream().collect(Collectors.toMap(Argue.IssueRow::issueNo, Argue.IssueRow::id));
        var known = argue.known(round, refs, List.of());
        int label = 0;
        for (JsonNode i : Argue.sorted(a.get("issues"))) {
            for (JsonNode q : i.get("open_questions")) { var wrong = ClaimCheck.problems(q.asString(), known); if (!wrong.isEmpty()) throw new Argue.Rejected("An open question has a problem. " + String.join(" ", wrong)); }
            UUID n = db.sql("INSERT INTO analysis (issue_id, agent_run_id, content) VALUES (?,?,?::jsonb) RETURNING id").params(issues.get(i.get("no").asInt()), run.id(), json.writeValueAsString(map("answer", i.get("view").get("answer").asString(), "open_questions", i.get("open_questions")))).query(UUID.class).single();
            int sort = 0;
            for (String part : List.of("FOR_COMPLAINANT", "FOR_ACCUSED", "LAW", "VIEW")) for (JsonNode c : part.equals("VIEW") ? i.get("view").get("reasons") : i.get(part.toLowerCase()))
                uses(argue.storeClaim("analysis_id", n, part, ++sort, "N" + ++label, null, c, refs, known), c, refs);
        }
    }

    private void storeCritic(Argue.Round round, Argue.Run run, JsonNode a, Map<String, Argue.Ref> refs) throws Argue.Rejected {
        argue.sameIssues(round, a);
        Map<Integer, UUID> issues = argue.issues(round.id()).stream().collect(Collectors.toMap(Argue.IssueRow::issueNo, Argue.IssueRow::id));
        int n = 0;
        for (JsonNode x : a.get("notes")) {
            String kind = x.get("kind").asString(), claim = x.get("claim").isNull() ? null : x.get("claim").asString(), defence = x.get("defence").isNull() ? null : x.get("defence").asString(), text = x.get("text").asString();
            boolean blocks = List.of("UNSUPPORTED", "WRONG_CITATION", "PERSON_COMMENT").contains(kind);
            var target = claim == null ? null : refs.get(claim);
            if (claim != null && (target == null || !target.kind().equals("CLAIM")) || blocks && claim == null) throw new Argue.Rejected("A note of kind " + kind + " must name a point that exists");
            if (kind.equals("MISSED_DEFENCE") && defence == null) throw new Argue.Rejected("A missed defence must be named");
            if (!x.get("issue_no").isNull() && !issues.containsKey(x.get("issue_no").asInt())) throw new Argue.Rejected("There is no issue " + x.get("issue_no").asInt());
            for (JsonNode r : x.get("refs")) if (!refs.containsKey(r.asString())) throw new Argue.Rejected("Unknown label: " + r.asString());
            if (!kind.equals("PERSON_COMMENT") && ClaimCheck.aboutAPerson(text)) throw new Argue.Rejected("A note comments on a person's character");
            db.sql("INSERT INTO critic_note (case_id, round_id, agent_run_id, claim_id, issue_id, kind, defence, text, refs, sort_no) VALUES (?,?,?,?,?,?,?,?,?::jsonb,?)")
                .params(round.caseId(), round.id(), run.id(), target == null ? null : target.id(), x.get("issue_no").isNull() ? null : issues.get(x.get("issue_no").asInt()), kind, defence, text, x.get("refs").toString(), ++n).update();
            // A point the critic faults is blocked until a person settles it.
            if (blocks) db.sql("UPDATE claim SET whole = 'NO', whole_note = CASE WHEN whole = 'NO' THEN whole_note || ' ' ELSE '' END || 'Critic: ' || ?, blocked = true WHERE id = ? AND whole <> 'UNCHECKED'").params(text, target.id()).update();
        }
        for (JsonNode i : a.get("issues")) check(round, "ISSUE", "" + i.get("no").asInt(), i);
        Set<String> keys = new HashSet<>();
        for (JsonNode d : a.get("defences")) { if (!keys.add(d.get("key").asString())) throw new Argue.Rejected("Defence given twice: " + d.get("key").asString()); check(round, "DEFENCE", d.get("key").asString(), d); }
    }
    private void check(Argue.Round round, String kind, String key, JsonNode x) { db.sql("INSERT INTO critic_check (round_id, kind, key, ok, reason) VALUES (?,?,?,?,?)").params(round.id(), kind, key, x.get("ok").asBoolean(), x.get("reason").asString()).update(); }

    private void storeOrder(Argue.Round round, Argue.Run run, JsonNode a, Map<String, Argue.Ref> refs) throws Argue.Rejected {
        argue.sameIssues(round, a);
        Map<Integer, UUID> issues = argue.issues(round.id()).stream().collect(Collectors.toMap(Argue.IssueRow::issueNo, Argue.IssueRow::id));
        String outcome = db.sql("SELECT outcome FROM case_decision WHERE id = ?").param(run.decisionId()).query(String.class).single();
        Limits l = limits(round);
        List<String> extra = new ArrayList<>(latest(findings(round.id())).stream().map(f -> f.finding() + " " + f.reason()).toList());
        extra.add(l.total() + " " + l.maxFine() + " " + String.join(" ", l.notes()));
        var known = argue.known(round, refs, extra);
        int n = 0, label = 0;
        UUID facts = part(run, ++n, "FACTS", null, Map.of());
        int sort = 0;
        for (JsonNode c : a.get("facts")) argue.storeClaim("order_part_id", facts, "FACTS", ++sort, "O" + ++label, null, c, refs, known);
        for (JsonNode i : Argue.sorted(a.get("issues"))) {
            int no = i.get("no").asInt();
            boolean rests = false;
            for (JsonNode k : i.get("reasons").get(0).get("cites")) rests |= k.get("ref").asString().equals("J" + no);
            if (!rests) throw new Argue.Rejected("The reasons on issue " + no + " must begin from the judge's finding, J" + no);
            UUID p = part(run, ++n, "REASONS", issues.get(no), Map.of());
            sort = 0;
            for (JsonNode c : i.get("reasons")) argue.storeClaim("order_part_id", p, "REASONS", ++sort, "O" + ++label, null, c, refs, known);
        }
        UUID d = part(run, ++n, "DIRECTIONS", null, Map.of());
        sort = 0;
        for (JsonNode c : a.get("directions")) argue.storeClaim("order_part_id", d, "DIRECTIONS", ++sort, "O" + ++label, null, c, refs, known);
        boolean wanted = outcome.equals("CONVICT") && l.total() != null;
        if (wanted ? a.get("options").size() < 2 : !a.get("options").isEmpty()) throw new Argue.Rejected(wanted ? "Give at least two options for sentence and compensation" : "Sentence options belong only to a conviction with a settled cheque amount");
        for (JsonNode o : a.get("options")) {
            int months = o.get("months").asInt();
            BigDecimal fine = o.get("fine").decimalValue(), comp = o.get("compensation").decimalValue();
            String name = "Option \"" + o.get("title").asString() + "\": ";
            String over = overLimit(round, months, fine, comp);
            if (over != null) throw new Argue.Rejected(name + over);
            if (months == 0 && fine.signum() == 0) throw new Argue.Rejected(name + "a conviction under section 138 carries jail, a fine, or both");
            var own = argue.known(round, refs, java.util.stream.Stream.concat(extra.stream(), java.util.stream.Stream.of(fine + " " + comp)).toList());
            if (!ClaimCheck.problems(o.get("title").asString(), own).isEmpty()) throw new Argue.Rejected(name + "the title has a figure or a remark that does not belong");
            UUID p = part(run, ++n, "OPTION", null, map("title", o.get("title").asString(), "months", months, "fine", fine, "compensation", comp));
            sort = 0;
            for (String part : List.of("for", "against")) for (JsonNode c : o.get(part)) argue.storeClaim("order_part_id", p, "OPTION_" + part.toUpperCase(), ++sort, "O" + ++label, null, c, refs, own);
        }
    }
    private UUID part(Argue.Run run, int sort, String kind, UUID issue, Map<String, Object> content) { return db.sql("INSERT INTO order_part (agent_run_id, sort_no, kind, issue_id, content) VALUES (?,?,?,?,?::jsonb) RETURNING id").params(run.id(), sort, kind, issue, json.writeValueAsString(content)).query(UUID.class).single(); }

    // ---- the draft ----

    private List<Object> cleared(List<Argue.ClaimView> claims, List<Argue.CiteView> cites, UUID home, String part) {
        return new ArrayList<>(claims.stream().filter(c -> home.equals(c.homeId()) && (part == null || part.equals(c.part())) && !c.blocked()).map(c -> map("text", c.text(), "sources", cites.stream().filter(k -> k.claimId().equals(c.id())).map(k -> map("label", k.label(), "kind", k.kind(), "quote", k.kind().equals("LAW") ? k.quote() : null, "passage_id", k.passageId(), "document_id", k.documentId(), "field_id", k.kind().equals("FACT") ? k.targetId() : null)).toList())).toList());
    }

    /** Builds the draft from what stands now and keeps it as a new version if anything changed. Nothing the AI proposed as a view goes in. */
    void snapshot(Argue.Round round, String because, String actor) {
        var claims = argue.claims(round.id()); var cites = argue.cites(round.id()); var args = argue.arguments(round.id()); var issues = argue.issues(round.id());
        List<Object> arguments = new ArrayList<>(), analysis = new ArrayList<>();
        for (var i : issues) {
            var row = map("issue_no", i.issueNo());
            for (String side : Argue.SIDES) {
                var mine = args.stream().filter(a -> a.issueId().equals(i.id()) && a.side().equals(side)).toList();
                var last = mine.stream().filter(a -> !a.rebuttal()).findFirst().orElse(null);
                row.put(side.toLowerCase(), map("conceded", last != null && last.stance().equals("CONCEDES"), "points", mine.stream().flatMap(a -> cleared(claims, cites, a.id(), null).stream()).toList()));
            }
            arguments.add(row);
        }
        for (var n : analysis(round.id())) analysis.add(map("issue_no", issueNo(round, n.issueId()), "for_complainant", cleared(claims, cites, n.id(), "FOR_COMPLAINANT"), "for_accused", cleared(claims, cites, n.id(), "FOR_ACCUSED"), "law", cleared(claims, cites, n.id(), "LAW"), "open_questions", json.readTree(n.openQuestions())));
        Map<String, Object> body = map("title", round.title(), "court", round.courtName(), "reference", round.reference(),
            "facts", argue.facts(round.caseId()).stream().map(f -> map("paper", Argue.paper(f), "detail", f.label(), "value", f.value(), "data_type", f.dataType(), "document_id", f.documentId(), "field_id", f.fieldId())).toList(),
            "checks", argue.results(round.checkRunId()).stream().map(r -> map("title", r.title(), "cheque", r.chequeNo(), "outcome", r.outcome(), "summary", r.summary())).toList(),
            "issues", issues.stream().map(i -> map("no", i.issueNo(), "question", i.question())).toList(), "arguments", arguments, "analysis", analysis,
            "left_out", claims.stream().filter(c -> c.blocked() && (c.part() == null || !c.part().startsWith("O") && !List.of("VIEW", "FACTS", "REASONS", "DIRECTIONS").contains(c.part()))).count());
        var latest = latest(findings(round.id()));
        Object findings = latest.size() < issues.size() || issues.isEmpty() ? null : latest.stream().map(f -> map("id", f.id(), "issue_no", issueNo(round, f.issueId()), "answer", f.answer(), "finding", f.finding(), "reason", f.reason(), "response", f.response(), "judge", f.judge())).toList();
        DecisionRow d = decision(round.id());
        Object order = null;
        if (findings != null && d != null && d.stands() && orderDone(d.id())) {
            List<Object> reasons = new ArrayList<>(), options = new ArrayList<>();
            Map<String, Object> o = map("outcome", d.outcome(), "sentence", OUTCOMES.get(d.outcome()), "judge_reason", d.reason(), "judge", d.judge());
            var parts = parts(d.id());
            for (PartRow p : parts) switch (p.kind()) {
                case "REASONS" -> reasons.add(map("issue_no", issueNo(round, p.issueId()), "points", cleared(claims, cites, p.id(), null)));
                case "OPTION" -> { var yes = cleared(claims, cites, p.id(), "OPTION_FOR"); if (!yes.isEmpty()) options.add(map("option", json.readTree(p.content()), "for", yes, "against", cleared(claims, cites, p.id(), "OPTION_AGAINST"))); }
                default -> o.put(p.kind().toLowerCase(), cleared(claims, cites, p.id(), null));
            }
            o.put("reasons", reasons); o.put("options", options);
            if (d.outcome().equals("CONVICT")) { Limits l = limits(round); o.put("limits", map("most_months", l.maxMonths(), "largest_fine", l.maxFine(), "cheque_total", l.total(), "notes", l.notes())); passed(d.id()).ifPresent(s -> o.put("passed", s)); }
            Set<UUID> ids = parts.stream().map(PartRow::id).collect(Collectors.toSet());
            o.put("left_out", claims.stream().filter(c -> ids.contains(c.homeId()) && c.blocked()).count());
            order = o;
        }
        String b = json.writeValueAsString(body), f = findings == null ? null : json.writeValueAsString(findings), o = order == null ? null : json.writeValueAsString(order);
        record Old(int version, boolean same) {}
        Old old = db.sql("SELECT version, round_id = ? AND body = ?::jsonb AND findings_text IS NOT DISTINCT FROM ?::jsonb AND order_text IS NOT DISTINCT FROM ?::jsonb AS same FROM draft_order WHERE case_id = ? ORDER BY version DESC LIMIT 1").params(round.id(), b, f, o, round.caseId()).query(Old.class).optional().orElse(null);
        if (old != null && old.same()) return;
        int version = old == null ? 1 : old.version() + 1;
        db.sql("INSERT INTO draft_order (case_id, round_id, version, body, findings_text, order_text, decision_id, made_because) VALUES (?,?,?,?::jsonb,?::jsonb,?::jsonb,?,?)").params(round.caseId(), round.id(), version, b, f, o, order == null ? null : d.id(), because).update();
        audit.add(actor, "DRAFT_VERSION_MADE", "case", round.caseId(), map("version", version, "because", because, "has_findings", f != null, "has_order", o != null, "sha256", FileVault.sha256((b + f + o).getBytes())));
    }
    private boolean orderDone(UUID decision) { return db.sql("SELECT count(*) FROM agent_run WHERE decision_id = ? AND stage = 'ORDER_CHECK' AND status = 'IMPORTED'").param(decision).query(Integer.class).single() > 0; }

    // ---- reading ----

    private List<AnalysisRow> analysis(UUID round) { return db.sql("SELECT n.id, n.issue_id, n.content->>'answer' AS answer, (n.content->'open_questions')::text AS open_questions FROM analysis n JOIN issue i ON i.id = n.issue_id WHERE i.round_id = ? ORDER BY i.issue_no").param(round).query(AnalysisRow.class).list(); }
    private List<PartRow> parts(UUID decision) { return db.sql("SELECT p.id, p.kind, p.issue_id, p.content::text AS content FROM order_part p JOIN agent_run r ON r.id = p.agent_run_id WHERE r.decision_id = ? AND r.status = 'IMPORTED' ORDER BY p.sort_no").param(decision).query(PartRow.class).list(); }
    private List<FindingRow> findings(UUID round) { return db.sql("SELECT f.id, f.issue_id, f.version, f.response, f.answer, f.finding, f.reason, u.display_name AS judge, f.recorded_at::text AS recorded_at FROM finding f JOIN issue i ON i.id = f.issue_id JOIN app_user u ON u.id = f.judge_id WHERE i.round_id = ? ORDER BY i.issue_no, f.version DESC").param(round).query(FindingRow.class).list(); }
    private static List<FindingRow> latest(List<FindingRow> all) { Set<UUID> seen = new HashSet<>(); return all.stream().filter(f -> seen.add(f.issueId())).toList(); }
    DecisionRow decision(UUID round) { return db.sql("SELECT d.id, d.version, d.outcome, d.reason, u.display_name AS judge, d.recorded_at::text AS recorded_at, decision_stands(d.id) AS stands FROM case_decision d JOIN app_user u ON u.id = d.judge_id WHERE d.round_id = ? ORDER BY d.version DESC LIMIT 1").param(round).query(DecisionRow.class).optional().orElse(null); }
    boolean viewShown(UUID caseId) { return db.sql("SELECT t.ai_view_visible FROM case_file c JOIN court t ON t.id = c.court_id WHERE c.id = ?").param(caseId).query(Boolean.class).single(); }

    View view(String reference) { return view(reference, null); }

    @GetMapping("/analysis") @Transactional(readOnly = true)
    View view(@PathVariable String reference, @RequestParam(name = "round", required = false) Integer version) {
        var v = checks.view(reference);
        var round = argue.pick(v.file().id(), version);
        if (round == null) return new View(v.file(), 0, 0, false, false, 0, true, false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, null, argue.defenceNames());
        var runs = argue.runs(round.id());
        boolean ready = Argue.done(runs, "CRITIC", null) != null, stale = round.version() < argue.latest(v.file().id()).version() || argue.stale(round, v), shown = viewShown(v.file().id());
        int waiting = (int) runs.stream().filter(r -> r.status().equals("PREPARED")).count();
        var issues = argue.issues(round.id());
        int newest = argue.latest(v.file().id()).version();
        if (!ready) return new View(v.file(), round.version(), newest, stale, false, waiting, shown, waiting == 0, issues, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, null, argue.defenceNames());
        var findings = findings(round.id());
        Set<UUID> found = findings.stream().map(FindingRow::issueId).collect(Collectors.toSet());
        // A court may switch the proposed view off. The judge then sees it only after recording a finding.
        Set<UUID> hidden = shown ? Set.of() : issues.stream().map(Argue.IssueRow::id).filter(i -> !found.contains(i)).collect(Collectors.toSet());
        var analysis = analysis(round.id()).stream().map(n -> hidden.contains(n.issueId()) ? new AnalysisRow(n.id(), n.issueId(), null, n.openQuestions()) : n).toList();
        Set<UUID> homes = analysis.stream().map(AnalysisRow::id).collect(Collectors.toSet()), hiddenHomes = analysis.stream().filter(n -> n.answer() == null).map(AnalysisRow::id).collect(Collectors.toSet());
        var claims = argue.claims(round.id()).stream().filter(c -> homes.contains(c.homeId()) && !(hiddenHomes.contains(c.homeId()) && c.part().equals("VIEW"))).toList();
        Set<UUID> ids = claims.stream().map(Argue.ClaimView::id).collect(Collectors.toSet());
        var notes = db.sql("SELECT n.id, n.kind, i.issue_no, CASE WHEN a.side IS NOT NULL THEN left(a.side, 1) ELSE '' END || c.label AS claim, n.claim_id, n.defence, n.text, n.refs::text AS refs FROM critic_note n LEFT JOIN claim c ON c.id = n.claim_id LEFT JOIN argument a ON a.id = c.argument_id LEFT JOIN analysis y ON y.id = c.analysis_id LEFT JOIN issue i ON i.id = coalesce(n.issue_id, a.issue_id, y.issue_id) WHERE n.round_id = ? ORDER BY n.sort_no").param(round.id()).query(NoteRow.class).list();
        var critic = db.sql("SELECT kind, key, ok, reason FROM critic_check WHERE round_id = ? ORDER BY kind DESC, length(key), key").param(round.id()).query(CheckRow.class).list();
        if (!hidden.isEmpty()) { Set<Integer> nos = issues.stream().filter(i -> hidden.contains(i.id())).map(Argue.IssueRow::issueNo).collect(Collectors.toSet()); notes = notes.stream().filter(n -> n.issueNo() != null && !nos.contains(n.issueNo())).toList(); critic = critic.stream().filter(c -> c.kind().equals("DEFENCE") || !nos.contains(Integer.parseInt(c.key()))).toList(); }
        DecisionRow d = decision(round.id());
        String step = d == null || !d.stands() ? null : orderDone(d.id()) ? "DONE" : runs.stream().filter(r -> d.id().equals(r.decisionId())).reduce((x, y) -> y).map(r -> r.status().equals("REJECTED") ? "REFUSED: " + r.error() : "WAITING").orElse("WAITING");
        return new View(v.file(), round.version(), newest, stale, true, waiting, shown, false, issues, analysis, claims, argue.cites(round.id()).stream().filter(k -> ids.contains(k.claimId())).toList(), notes, critic, findings, d, step, argue.defenceNames());
    }

    @GetMapping({"/drafts", "/drafts/{version}"}) @Transactional(readOnly = true)
    Draft draft(@PathVariable String reference, @PathVariable(required = false) Integer version) {
        var v = checks.view(reference);
        var versions = db.sql("SELECT version, made_because, created_at::text AS created_at, findings_text IS NOT NULL AS has_findings, order_text IS NOT NULL AS has_order FROM draft_order WHERE case_id = ? ORDER BY version DESC").param(v.file().id()).query(DraftRow.class).list();
        if (versions.isEmpty()) return new Draft(v.file(), versions, 0, null, false, null, null, null);
        int want = version == null ? versions.getFirst().version() : version;
        record Text(UUID roundId, String label, String body, String findings, String orderText, Boolean stands) {}
        Text t = db.sql("SELECT round_id, label, body::text AS body, findings_text::text AS findings, order_text::text AS order_text, CASE WHEN decision_id IS NOT NULL THEN decision_stands(decision_id) END AS stands FROM draft_order WHERE case_id = ? AND version = ?").params(v.file().id(), want).query(Text.class).optional().orElseThrow(() -> Problem.missing("Draft"));
        var round = argue.latest(v.file().id());
        boolean current = want == versions.getFirst().version() && round != null && round.id().equals(t.roundId()) && !argue.stale(round, v) && !Boolean.FALSE.equals(t.stands());
        return new Draft(v.file(), versions, want, t.label(), current, t.body(), t.findings(), t.orderText());
    }

    // ---- what a person records, one at a time ----

    boolean stillHidden(UUID caseId) { var r = argue.latest(caseId); return r != null && !viewShown(caseId) && latest(findings(r.id())).size() < argue.issues(r.id()).size(); }

    Argue.Round open(Checks.View v) {
        argue.lock(v.file().id());
        argue.mustBeOpen(v.file().id());
        var round = argue.latest(v.file().id());
        if (round == null || Argue.done(argue.runs(round.id()), "CRITIC", null) == null) throw Problem.conflict("The analysis is not finished.");
        if (argue.stale(round, v)) throw Problem.conflict("The facts or rules have changed. Start a new round first.");
        return round;
    }
    static String need(String s, String what) { if (s == null || s.isBlank()) throw Problem.bad(what); if (s.length() > 5000) throw Problem.bad("Keep it under 5,000 characters."); return s.strip(); }

    @PostMapping("/findings") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void record(@PathVariable String reference, @RequestBody NewFinding n, @AuthenticationPrincipal Security.User u) {
        var v = checks.view(reference);
        var round = open(v);
        var issue = argue.issues(round.id()).stream().filter(i -> i.id().equals(n.issueId())).findFirst().orElseThrow(() -> Problem.missing("Issue"));
        String reason = need(n.reason(), "Give your reason."), answer = n.answer(), text;
        if (n.response() == null || !List.of("AGREE", "DISAGREE", "EDIT").contains(n.response())) throw Problem.bad("Choose agree, disagree or edit.");
        int version = findings(round.id()).stream().filter(f -> f.issueId().equals(issue.id())).mapToInt(FindingRow::version).max().orElse(0);
        if (version != n.afterVersion()) throw Problem.conflict("This finding was changed since you opened the page. Reload it.");
        var view = analysis(round.id()).stream().filter(a -> a.issueId().equals(issue.id())).findFirst().orElseThrow();
        String proposed = argue.claims(round.id()).stream().filter(c -> view.id().equals(c.homeId()) && c.part().equals("VIEW") && !c.blocked()).map(Argue.ClaimView::text).collect(Collectors.joining(" "));
        if (n.response().equals("AGREE")) {
            if (!viewShown(v.file().id()) && version == 0) throw Problem.conflict("This court does not show the proposed view first. Write your own finding.");
            if (proposed.isEmpty()) throw Problem.conflict("No reason for the proposed view passed its source check, so there is nothing to agree with. Write your own finding.");
            text = proposed; answer = view.answer();
        } else {
            text = need(n.finding(), "Write your finding.");
            if (answer == null || !List.of("YES", "NO", "OPEN").contains(answer)) throw Problem.bad("Answer the question: yes, no, or cannot be decided yet.");
            if (n.response().equals("DISAGREE") && answer.equals(view.answer())) throw Problem.bad("Your answer is the same as the proposed one. Choose edit instead.");
            if (n.response().equals("EDIT") && text.equals(proposed) && answer.equals(view.answer())) throw Problem.bad("Nothing was edited. Choose agree instead.");
        }
        UUID id = db.sql("INSERT INTO finding (issue_id, version, response, answer, finding, reason, judge_id) VALUES (?,?,?,?,?,?,?) RETURNING id").params(issue.id(), version + 1, n.response(), answer, text, reason, u.id()).query(UUID.class).single();
        audit.add(u.username(), "FINDING_RECORDED", "finding", id, Map.of("case", reference, "issue", issue.issueNo(), "version", version + 1, "response", n.response(), "answer", answer, "sha256", FileVault.sha256((text + "\n" + reason).getBytes())));
        argue.dropOrders(round, u);
        snapshot(round, "The judge recorded a finding on issue " + issue.issueNo(), u.username());
    }

    @PostMapping("/decision") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void decide(@PathVariable String reference, @RequestBody NewDecision n, @AuthenticationPrincipal Security.User u) {
        var v = checks.view(reference);
        var round = open(v);
        if (n.outcome() == null || !OUTCOMES.containsKey(n.outcome())) throw Problem.bad("Choose what the case comes to.");
        String reason = need(n.reason(), "Give your reason.");
        if (latest(findings(round.id())).size() < argue.issues(round.id()).size()) throw Problem.conflict("Record a finding on every issue first.");
        DecisionRow old = decision(round.id());
        if ((old == null ? 0 : old.version()) != n.afterVersion()) throw Problem.conflict("The decision was changed since you opened the page. Reload it.");
        UUID id = db.sql("INSERT INTO case_decision (round_id, version, outcome, reason, judge_id) VALUES (?,?,?,?,?) RETURNING id").params(round.id(), n.afterVersion() + 1, n.outcome(), reason, u.id()).query(UUID.class).single();
        audit.add(u.username(), "CASE_DECIDED", "case_decision", id, Map.of("case", reference, "version", n.afterVersion() + 1, "outcome", n.outcome(), "sha256", FileVault.sha256(reason.getBytes())));
        argue.dropOrders(round, u);
        snapshot(round, "The judge decided what the case comes to", u.username());
        argue.advance(round, true);
    }

    /** Overrules the source checker on one point. A missing or misquoted source cannot be waved through. */
    @PostMapping("/claims/{claim}/support") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void settle(@PathVariable String reference, @PathVariable UUID claim, @RequestBody Reason r, @AuthenticationPrincipal Security.User u) {
        var v = checks.view(reference);
        var round = open(v);
        var c = argue.claims(round.id()).stream().filter(x -> x.id().equals(claim)).findFirst().orElseThrow(() -> Problem.missing("Point"));
        String reason = need(r.reason(), "Say why the sources do support this point.");
        if (!c.blocked()) throw Problem.conflict("This point is not blocked.");
        if (argue.cites(round.id()).stream().anyMatch(k -> k.claimId().equals(claim) && !k.ok())) throw Problem.conflict("A source here is missing or misquoted. That can't be waved through.");
        if (c.whole().equals("UNCHECKED")) throw Problem.conflict("The sources of this point have not been checked yet.");
        db.sql("INSERT INTO support_resolution (claim_id, reason, person) VALUES (?,?,?)").params(claim, reason, u.id()).update();
        db.sql("UPDATE citation SET supports = 'RESOLVED_BY_PERSON' WHERE claim_id = ? AND supports = 'NO'").param(claim).update();
        db.sql("UPDATE claim SET whole = CASE whole WHEN 'NO' THEN 'RESOLVED_BY_PERSON' ELSE whole END, blocked = false WHERE id = ?").param(claim).update();
        audit.add(u.username(), "SUPPORT_SETTLED", "claim", claim, Map.of("case", reference, "point", c.label(), "reason", reason));
        snapshot(round, "A blocked point was settled by a person", u.username());
    }
}
