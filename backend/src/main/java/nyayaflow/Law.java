package nyayaflow;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The law library: search, reading a passage, checking citations, and a lawyer's review. */
@RestController
@RequestMapping("/api")
class Law {
    record Hit(UUID passageId, String sourceTitle, String citation, String kind, String locator, String heading, String snippet, String status, LocalDate inForceFrom, LocalDate inForceTo, boolean exact) {}
    record Page(List<Hit> acts, List<Hit> judgments, boolean judgmentsFirst) {}
    record Passage(UUID id, String sourceTitle, String citation, String kind, String locator, String heading, String text, Integer page, String url, LocalDate retrievedOn, String status, LocalDate inForceFrom, LocalDate inForceTo, UUID previous, UUID next) {}
    record SourceView(UUID id, String kind, String title, String citation, String url, LocalDate retrievedOn, String sha256, LocalDate inForceFrom, LocalDate inForceTo, String status, int passages, UUID first) {}
    record HolidayView(UUID id, String courtId, LocalDate day, String name, boolean open, String status, String citation, String url) {}
    record ReviewView(UUID targetId, String decision, String note, String reviewer, String at) {}
    record ReviewRequest(@NotNull @Pattern(regexp = "RULE|HOLIDAY|SOURCE") String kind, @NotNull UUID targetId, @NotNull @Pattern(regexp = "CONFIRMED|PROBLEM") String decision, @Size(max = 2000) String note) {}
    record CheckRequest(@NotBlank @Size(max = 20000) String text) {}

    /** Everyday words and what the law calls the same thing. Added to the word search only. */
    private static final Map<String, String> LEGAL_WORDS = Map.ofEntries(Map.entry("bounce|bounced|bouncing", "dishonour returned unpaid"), Map.entry("settle|settled|settling|settlement", "compounding compoundable"), Map.entry("late|delay|delayed", "condonation sufficient cause prescribed period"),
        Map.entry("excuse|excused|forgive", "condonation satisfies"), Map.entry("pending", "immediately before force repeal"), Map.entry("whatsapp|email|sms|screenshot|cctv", "electronic record computer output certificate"), Map.entry("time limit|deadline", "limitation prescribed period"),
        Map.entry("jail|prison|punishment", "imprisonment punished fine"), Map.entry("lawyer's notice|legal notice", "demand notice in writing"), Map.entry("consent|agree|agreement", "consent"), Map.entry("lent|lend|lender|loan", "loan advanced"), Map.entry("old law|new law", "repeal savings"));

    private static final List<String[]> HINDI = hindi();
    private static List<String[]> hindi() {
        try (var in = Library.open("/law/hindi-terms.tsv")) { return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().filter(l -> !l.startsWith("#") && l.contains("\t")).map(l -> l.split("\t")).toList(); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    /** The English legal words behind a Hindi question, or nothing for an English one. */
    static String gloss(String q) {
        String text = java.text.Normalizer.normalize(q, java.text.Normalizer.Form.NFC);
        return HINDI.stream().filter(h -> java.util.regex.Pattern.compile("(?<![\\p{L}\\p{M}])(?:" + java.text.Normalizer.normalize(h[0], java.text.Normalizer.Form.NFC) + ")").matcher(text).find()).map(h -> h[1]).collect(java.util.stream.Collectors.joining(" "));
    }

    private final JdbcClient db;
    private final Embedder model;
    private final Citations citations;
    private final AuditLog audit;

    Law(JdbcClient db, Embedder model, Citations citations, AuditLog audit) { this.db = db; this.model = model; this.citations = citations; this.audit = audit; }

    @GetMapping("/law")
    Map<String, Object> law() {
        return Map.of("rules", db.sql(Checks.RULES + " WHERE r.replaced_by IS NULL ORDER BY r.effective_to NULLS FIRST, s.kind DESC, s.title, r.title").query(Checks.RuleView.class).list(),
            "holidays", db.sql("SELECT h.id, h.court_id, h.day, h.name, h.open, h.status, s.citation, s.url FROM holiday h JOIN legal_source s ON s.id = h.source_id ORDER BY h.court_id, h.day").query(HolidayView.class).list(),
            "sources", db.sql("SELECT s.id, s.kind, s.title, s.citation, s.url, s.retrieved_on, s.sha256, s.in_force_from, s.in_force_to, s.status, (SELECT count(*)::int FROM source_passage p WHERE p.source_id = s.id) AS passages, (SELECT id FROM source_passage p WHERE p.source_id = s.id ORDER BY sort_no LIMIT 1) AS first FROM legal_source s WHERE s.key IS NOT NULL ORDER BY s.kind DESC, s.in_force_from DESC").query(SourceView.class).list(),
            "reviews", db.sql("SELECT DISTINCT ON (r.target_id) r.target_id, r.decision, r.note, u.display_name AS reviewer, r.at::text AS at FROM law_review r JOIN app_user u ON u.id = r.reviewer ORDER BY r.target_id, r.at DESC").query(ReviewView.class).list());
    }

    /** Words and meaning are ranked separately, then combined. The cheque law and its judgments get a small head start over the general codes. A section or judgment named in the question comes first. */
    @GetMapping("/law/search")
    Page search(@RequestParam @NotBlank @Size(max = 500) String q) {
        var all = search(q, 60); // Acts and judgments are listed apart, so neither hides the other
        return new Page(all.stream().filter(h -> h.kind().equals("STATUTE")).limit(5).toList(), all.stream().filter(h -> h.kind().equals("JUDGMENT")).limit(8).toList(), !all.isEmpty() && all.getFirst().kind().equals("JUDGMENT"));
    }

    List<Hit> search(String q, int limit) {
        String gloss = gloss(q), low = q.toLowerCase(java.util.Locale.ENGLISH), words = q + " " + gloss + LEGAL_WORDS.entrySet().stream().filter(e -> low.matches("(?s).*\\b(" + e.getKey() + ")\\b.*")).map(e -> " " + e.getValue()).collect(java.util.stream.Collectors.joining());
        String named = citations.check(q).citations().stream().filter(i -> i.passageId() != null && (i.status() == Citations.Status.FOUND || i.status() == Citations.Status.NEEDS_PLACE)).map(i -> i.passageId().toString()).distinct().limit(5).collect(java.util.stream.Collectors.joining(","));
        return db.sql("""
            WITH meaning AS ((SELECT passage_id, chunk_no, rank() OVER (ORDER BY embedding <=> CAST(:v AS vector)) AS n FROM passage_chunk ORDER BY n FETCH FIRST 60 ROWS WITH TIES)
              UNION ALL (SELECT passage_id, chunk_no, rank() OVER (ORDER BY embedding <=> CAST(:g AS vector)) AS n FROM passage_chunk WHERE :g IS NOT NULL ORDER BY n FETCH FIRST 60 ROWS WITH TIES)),
            word AS (SELECT passage_id, chunk_no, rank() OVER (ORDER BY sum(score) DESC) AS n FROM chunk_word WHERE word = ANY(tsvector_to_array(to_tsvector('english', :q))) GROUP BY 1, 2 ORDER BY n FETCH FIRST 60 ROWS WITH TIES),
            named AS (SELECT p AS passage_id, 1 AS chunk_no, 1 AS n FROM unnest(string_to_array(:named, ',')::uuid[]) p),
            scored AS (SELECT passage_id, chunk_no, sum(s) AS s, bool_or(exact) AS exact FROM (SELECT passage_id, chunk_no, 1.0 / (30 + n) AS s, false AS exact FROM meaning UNION ALL SELECT passage_id, chunk_no, 1.0 / (30 + n), false FROM word UNION ALL SELECT passage_id, chunk_no, 1, true FROM named) x GROUP BY 1, 2),
            best AS (SELECT DISTINCT ON (passage_id) passage_id, chunk_no, s, exact FROM scored ORDER BY passage_id, s DESC, chunk_no)
            SELECT p.id AS passage_id, s.title AS source_title, s.citation, s.kind, p.locator, p.heading, c.text AS snippet, s.status, s.in_force_from, s.in_force_to, b.exact
            FROM best b JOIN passage_chunk c ON c.passage_id = b.passage_id AND c.chunk_no = CASE WHEN b.chunk_no > 100 THEN 1 ELSE b.chunk_no END JOIN source_passage p ON p.id = b.passage_id JOIN legal_source s ON s.id = p.source_id ORDER BY b.s * CASE WHEN s.key = 'ni' THEN 1.25 WHEN s.kind = 'JUDGMENT' THEN 1.1 ELSE 1 END DESC, s.in_force_from DESC, s.key, p.sort_no, p.locator LIMIT :limit""")
            .param("v", java.util.Arrays.toString(model.query(q))).param("g", gloss.isEmpty() ? null : java.util.Arrays.toString(model.query(gloss)), java.sql.Types.VARCHAR).param("q", words).param("named", named).param("limit", limit).query(Hit.class).list();
    }

    @GetMapping("/law/passages/{id}")
    Passage passage(@PathVariable UUID id) {
        return db.sql("""
            SELECT p.id, s.title AS source_title, s.citation, s.kind, p.locator, p.heading, p.text, p.page, s.url, s.retrieved_on, s.status, s.in_force_from, s.in_force_to,
              (SELECT x.id FROM source_passage x WHERE x.source_id = p.source_id AND x.sort_no = p.sort_no - 1) AS previous, (SELECT x.id FROM source_passage x WHERE x.source_id = p.source_id AND x.sort_no = p.sort_no + 1) AS next
            FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE p.id = ? AND s.key IS NOT NULL""").param(id).query(Passage.class).optional().orElseThrow(() -> Problem.missing("Passage"));
    }

    @PostMapping("/citations/check")
    Citations.Report check(@Valid @RequestBody CheckRequest r, @AuthenticationPrincipal Security.User u) {
        var report = citations.check(r.text());
        audit.add(u.username(), "CITATIONS_CHECKED", "text", FileVault.sha256(r.text().getBytes(java.nio.charset.StandardCharsets.UTF_8)), Map.of("citations", report.citations().size(), "quotes", report.quotes().size(), "blocked", report.blocked()));
        return report;
    }

    /** One item at a time. The database checks the reviewer's role and changes the status itself. */
    @PostMapping("/law/reviews") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    void review(@Valid @RequestBody ReviewRequest r, @AuthenticationPrincipal Security.User u) {
        if (r.decision().equals("PROBLEM") && (r.note() == null || r.note().isBlank())) throw Problem.bad("Say what is wrong.");
        String what = db.sql(switch (r.kind()) { case "RULE" -> "SELECT rule_key || ' v' || version FROM legal_rule WHERE id = ? AND replaced_by IS NULL"; case "HOLIDAY" -> "SELECT court_id || ' ' || day FROM holiday WHERE id = ?"; default -> "SELECT key FROM legal_source WHERE id = ? AND key IS NOT NULL"; })
            .param(r.targetId()).query(String.class).optional().orElseThrow(() -> Problem.missing("Item"));
        db.sql("INSERT INTO law_review (kind, target_id, decision, note, reviewer) VALUES (?,?,?,?,?)").params(r.kind(), r.targetId(), r.decision(), r.note() == null || r.note().isBlank() ? null : r.note().trim(), u.id()).update();
        audit.add(u.username(), "LAW_REVIEWED", r.kind().toLowerCase(), r.targetId(), Map.of("item", what, "decision", r.decision()));
    }
}
