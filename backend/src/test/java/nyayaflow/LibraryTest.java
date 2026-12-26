package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The real library, the real search model and the real database rules. */
@SpringBootTest
@AutoConfigureMockMvc
class LibraryTest {
    @Autowired MockMvc web;
    @Autowired JdbcClient db;
    @Autowired UserDetailsService users;
    @Autowired ObjectMapper json;
    @Autowired Law law;
    @Autowired Embedder model;
    @Autowired Citations citations;
    @Autowired TransactionTemplate tx;
    static final Path EVALS = Path.of(System.getenv().getOrDefault("EVALS_DIR", "../evals"));

    Security.User who(String name) { return (Security.User) users.loadUserByUsername(name); }
    UUID passage(String key, String place) { return db.sql("SELECT p.id FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key = ? AND p.locator = ?").params(key, place).query(UUID.class).single(); }

    // ---- what was loaded ----

    @Test void theLibraryIsWholeAndUnverified() {
        assertEquals(41, count("SELECT count(*) FROM legal_source WHERE key IS NOT NULL"));
        assertEquals(0, count("SELECT count(*) FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key IS NOT NULL AND NOT EXISTS (SELECT FROM passage_chunk c WHERE c.passage_id = p.id)"));
        // Every section number in the arrangement of these Acts, counted from the Acts themselves.
        for (var e : Map.of("bnss", 531, "bsa", 170, "crpc", 484, "iea", 167).entrySet())
            for (int n = 1; n <= e.getValue(); n++) assertEquals(1, count("SELECT count(*) FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key = '" + e.getKey() + "' AND p.locator = 'Section " + n + "'"), e.getKey() + " " + n);
        for (String s : List.of("6", "87", "118", "138", "139", "140", "141", "142", "142A", "143", "143A", "144", "145", "146", "147", "148")) assertNotNull(passage("ni", "Section " + s));
        assertEquals(0, count("SELECT count(*) FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key IS NOT NULL AND (p.text ~* 'livelaw\\.in|taxguru|judis\\.nic' OR p.text ~ '[a-z] JUDGMENT [a-z]')"), "headers and watermarks");
    }

    @Test void everyRuleQuotesItsSource() {
        assertEquals(0, count("SELECT count(*) FROM legal_rule r JOIN source_passage p ON p.id = r.passage_id WHERE r.quote IS NOT NULL AND NOT quote_in(r.quote, p.text, 12)"));
        var outside = db.sql("SELECT r.rule_key FROM legal_rule r JOIN source_passage p ON p.id = r.passage_id JOIN legal_source s ON s.id = p.source_id WHERE r.replaced_by IS NULL AND s.key IS NULL ORDER BY 1").query(String.class).list();
        assertEquals(List.of("court_week.DELHI", "court_week.GURUGRAM", "month_day_before", "validity_months"), outside, "rules still resting on a source that is not in the library");
        assertEquals(0, count("SELECT count(*) FROM (SELECT rule_key FROM legal_rule WHERE replaced_by IS NULL GROUP BY rule_key HAVING count(*) > 1) x"));
    }

    @Test void storedVectorsStillMatchTheModel() throws Exception {
        List<JsonNode> all = Library.sources();
        for (int[] at : new int[][] {{0, 140}, {3, 200}, {8, 14}, {20, 5}}) {
            JsonNode s = all.get(at[0]), p = s.get("passages").get(at[1]);
            float[] now = model.passage(Library.context(s, p, p.get("chunks").get(0).asString()));
            double close = 1 - db.sql("SELECT embedding <=> CAST(? AS vector) FROM passage_chunk WHERE passage_id = ? AND chunk_no = 1").params(java.util.Arrays.toString(now), passage(s.get("key").asString(), p.get("locator").asString())).query(Double.class).single();
            assertTrue(close > 0.98, p.get("locator").asString() + " " + close);
        }
    }

    // ---- search ----

    @Test void searchFindsKnownPassages() throws Exception {
        List<String> low = new ArrayList<>();
        for (String set : List.of("search", "search-heldout")) for (String language : List.of("en", "hi")) {
            int shown = 0, five = 0, first = 0, total = 0;
            for (JsonNode q : json.readTree(Files.readString(EVALS.resolve(set + ".json"))).get(language)) {
                var ids = new ArrayList<UUID>();
                q.get("want").forEach(w -> ids.add(passage(w.asString().substring(0, w.asString().indexOf(' ')), w.asString().substring(w.asString().indexOf(' ') + 1))));
                var mixed = law.search(q.get("q").asString(), 5);
                var page = law.search(q.get("q").asString());
                var top = java.util.stream.Stream.concat(page.acts().stream().limit(5), page.judgments().stream().limit(5)).toList();
                boolean ok = top.stream().anyMatch(h -> ids.contains(h.passageId()));
                total++; if (ok) shown++;
                if (mixed.stream().anyMatch(h -> ids.contains(h.passageId()))) five++;
                if (ids.contains(mixed.getFirst().passageId())) first++;
                if (!ok) System.out.println("SEARCH MISS " + set + " \"" + q.get("q").asString() + "\" gave " + top.stream().map(h -> h.sourceTitle() + " " + h.locator()).toList());
            }
            System.out.println("SEARCH " + (set.equals("search") ? "tuned on, " : "held out, ") + language + ": right passage on the page " + shown + " of " + total + ", in the best five overall " + five + ", in first place " + first);
            if (shown < total * 0.8) low.add(set + " " + language + " " + shown + "/" + total);
        }
        assertEquals(List.of(), low);
    }

    @Test void aNamedSectionOrCaseComesFirst() {
        assertEquals("Section 143A", law.search("section 143A", 5).getFirst().locator());
        assertEquals("Para 14", law.search("Rangappa v. Sri Mohan para 14", 5).getFirst().locator());
        assertEquals("Sainaba v. State of Kerala", law.search("2026 INSC 1069", 5).getFirst().sourceTitle());
        // a paragraph printed over two pages, named the way the app shows it
        assertEquals("Para 17, page 16", law.search("Bijoy Kumar Moni v. Paresh Manna, Para 17, page 16", 5).getFirst().locator());
        assertFalse(law.search("'); DROP TABLE claim; -- & | ! :*", 5).isEmpty());
    }

    // ---- the gate, on free text ----

    @Test void genuineCitationsPassAndFakesAreBlocked() throws Exception {
        JsonNode file = json.readTree(Files.readString(EVALS.resolve("citations.json")));
        List<String> wrong = new ArrayList<>();
        for (JsonNode t : file.get("genuine")) { var r = citations.check(t.asString()); if (r.citations().isEmpty() || r.blocked()) wrong.add("BLOCKED IN ERROR " + t.asString() + " -> " + r); }
        for (JsonNode t : file.get("fake")) { var r = citations.check(t.asString()); if (!r.blocked()) wrong.add("LET THROUGH " + t.asString() + " -> " + r); }
        System.out.println("CITATIONS: " + file.get("genuine").size() + " genuine, " + file.get("fake").size() + " fake, " + wrong.size() + " wrong");
        assertEquals(List.of(), wrong);
    }

    @Test void everySourceAnswersToItsOwnNameAndNumberAndNoOther() {
        record S(String key, String title, String citation) {}
        var all = db.sql("SELECT key, title, citation FROM legal_source WHERE key IS NOT NULL AND kind = 'JUDGMENT' AND title LIKE '% v. %' AND citation NOT LIKE 'Judgment of%'").query(S.class).list();
        for (S s : all) {
            var own = citations.check(s.title() + ", " + s.citation().replaceAll(", \\[.*", "")).citations();
            assertEquals(List.of(Citations.Status.NEEDS_PLACE), own.stream().map(Citations.Item::status).toList(), s.title() + own);
            for (S other : all) if (other != s) {
                var mixed = citations.check(s.title() + ", " + other.citation().replaceAll(", \\[.*", "")).citations();
                assertEquals(List.of(Citations.Status.NAME_MISMATCH), mixed.stream().map(Citations.Item::status).toList(), s.title() + " with " + other.citation() + mixed);
            }
        }
    }

    // ---- the gate, inside the database ----

    @Test void theDatabaseItselfBlocksBadCitations() {
        UUID claim = claim(), p = passage("ni", "Section 139");
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO citation (claim_id, passage_id, quote) VALUES (?,?,'x')").params(claim, UUID.randomUUID()).update(), "a passage that does not exist");
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET blocked = false WHERE id = ?").param(claim).update(), "no citation at all");
        // A program that lies about the match and the support is overruled.
        UUID bad = db.sql("INSERT INTO citation (claim_id, passage_id, quote, quote_matches, supports) VALUES (?,?,'It shall be presumed, unless the contrary is proved, that the drawer owed the money',true,'YES') RETURNING id").params(claim, p).query(UUID.class).single();
        assertEquals("false UNCHECKED", db.sql("SELECT quote_matches || ' ' || supports FROM citation WHERE id = ?").param(bad).query(String.class).single());
        db.sql("UPDATE citation SET quote_matches = true, supports = 'YES' WHERE id = ?").param(bad).update();
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET blocked = false WHERE id = ?").param(claim).update(), "a wrong quote stays wrong");

        UUID good = claim();
        UUID c = db.sql("INSERT INTO citation (claim_id, passage_id, quote) VALUES (?,?,'It shall be presumed, unless the contrary is proved') RETURNING id").params(good, p).query(UUID.class).single();
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET blocked = false WHERE id = ?").param(good).update(), "support has not been checked");
        db.sql("UPDATE citation SET supports = 'YES' WHERE id = ?").param(c).update();
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET blocked = false WHERE id = ?").param(good).update(), "the sources together have not been checked");
        db.sql("UPDATE claim SET whole = 'YES', blocked = false WHERE id = ?").param(good).update();
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO citation (claim_id, passage_id, quote) VALUES (?,?,'It shall be presumed')").params(good, p).update(), "nothing can be slipped in after clearing");
        db.sql("UPDATE citation SET supports = 'NO' WHERE id = ?").param(c).update();
        assertTrue(db.sql("SELECT blocked FROM claim WHERE id = ?").param(good).query(Boolean.class).single(), "blocked again");
        for (String sql : List.of("UPDATE source_passage SET text = 'x'", "UPDATE passage_chunk SET text = 'x'", "INSERT INTO source_passage (source_id, locator, text) SELECT id, 'x', 'x' FROM legal_source LIMIT 1", "UPDATE citation SET quote = 'x'")) assertThrows(DataAccessException.class, () -> db.sql(sql).update(), sql);
    }

    @Test void quotesMayDropWordsOnlyWhereTheySaySo() {
        String body = "The complaint shall not be filed before fifteen days have passed.";
        assertTrue(match("complaint shall not be filed", body) && match("The COMPLAINT  shall\nnot be filed,", body) && match("The complaint shall not [...] fifteen days have passed", body) && match("The complaint shall not … fifteen days have passed", body));
        assertFalse(match("The complaint shall be filed before", body), "a dropped word");
        assertFalse(match("fifteen days have passed [...] The complaint shall not", body), "out of order");
        assertFalse(match("The complaint shall not [...] days", body), "a fragment too short to mean anything");
        assertFalse(match("", body) || match("[...]", body) || match("...", body));
    }
    private boolean match(String q, String body) { return db.sql("SELECT quote_in(?, ?, 12)").params(q, body).query(Boolean.class).single(); }

    private UUID claim() {
        UUID by = who("clerk").id();
        UUID c = db.sql("INSERT INTO case_file (reference, title, court_id, synthetic, created_by) VALUES (?,'t','DELHI',true,?) RETURNING id").params("T-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), by).query(UUID.class).single();
        db.sql("INSERT INTO prompt_version (sha256, content) VALUES ('test','{}') ON CONFLICT DO NOTHING").update();
        UUID run = db.sql("INSERT INTO agent_run (case_id, agent, provider, requested_model, prompt_sha256, input_sha256, job_folder, status, created_by) VALUES (?,'test','test','test','test','test',?,'PREPARED',?) RETURNING id").params(c, UUID.randomUUID().toString(), by).query(UUID.class).single();
        UUID issue = db.sql("INSERT INTO issue (case_id, issue_no, question) VALUES (?,1,'q') RETURNING id").param(c).query(UUID.class).single();
        UUID arg = db.sql("INSERT INTO argument (issue_id, agent_run_id, side, text) VALUES (?,?,'ACCUSED','a') RETURNING id").params(issue, run).query(UUID.class).single();
        return db.sql("INSERT INTO claim (argument_id, text) VALUES (?,'c') RETURNING id").param(arg).query(UUID.class).single();
    }

    // ---- lawyer review ----

    @Test void onlyALawyerReviewsAndOnlyOneThingAtATime() throws Exception {
        UUID rule = db.sql("SELECT id FROM legal_rule WHERE rule_key = 'section_map'").query(UUID.class).single(), source = db.sql("SELECT id FROM legal_source WHERE key = 'pune-bar'").query(UUID.class).single();
        String confirm = "{\"kind\":\"RULE\",\"targetId\":\"" + rule + "\",\"decision\":\"CONFIRMED\"}";
        for (String name : List.of("clerk", "judge", "admin")) web.perform(post("/api/law/reviews").contentType("application/json").content(confirm).with(user(who(name))).with(csrf())).andExpect(status().isForbidden());
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO law_review (kind, target_id, decision, reviewer) VALUES ('RULE',?,'CONFIRMED',?)").params(rule, who("judge").id()).update(), "the database checks the role too");
        web.perform(post("/api/law/reviews").contentType("application/json").content("{\"kind\":\"SOURCE\",\"targetId\":\"" + source + "\",\"decision\":\"PROBLEM\"}").with(user(who("lawyer"))).with(csrf())).andExpect(status().isBadRequest());
        web.perform(post("/api/law/reviews").contentType("application/json").content(confirm).with(user(who("lawyer"))).with(csrf())).andExpect(status().isNoContent());
        assertEquals("verified", db.sql("SELECT status FROM legal_rule WHERE id = ?").param(rule).query(String.class).single());
        web.perform(post("/api/law/reviews").contentType("application/json").content("{\"kind\":\"RULE\",\"targetId\":\"" + rule + "\",\"decision\":\"PROBLEM\",\"note\":\"Row 3 is wrong\"}").with(user(who("lawyer"))).with(csrf())).andExpect(status().isNoContent());
        web.perform(get("/api/law").with(user(who("judge")))).andExpect(jsonPath("$.rules[?(@.ruleKey=='section_map')].status").value("disputed")).andExpect(jsonPath("$.reviews[?(@.targetId=='" + rule + "')].note").value("Row 3 is wrong"));
        assertThrows(DataAccessException.class, () -> tx.executeWithoutResult(_ -> { for (int i = 0; i < 2; i++) db.sql("INSERT INTO law_review (kind, target_id, decision, reviewer) VALUES ('SOURCE',?,'CONFIRMED',?)").params(source, who("lawyer").id()).update(); }), "no bulk confirming");
        for (String sql : List.of("UPDATE legal_rule SET status = 'verified'", "UPDATE legal_source SET status = 'verified'", "UPDATE holiday SET status = 'verified'", "DELETE FROM law_review", "UPDATE law_review SET note = 'x'")) assertThrows(DataAccessException.class, () -> db.sql(sql).update(), sql);
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action = 'LAW_REVIEWED' AND entity_id = '" + rule + "'"));
    }

    @Test void checkingACitationIsLoggedWithoutItsText() throws Exception {
        web.perform(post("/api/citations/check").contentType("application/json").content("{\"text\":\"2025 INSC 9999 private words\"}").with(user(who("judge"))).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.blocked").value(true)).andExpect(jsonPath("$.citations[0].status").value("NOT_IN_LIBRARY"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action = 'CITATIONS_CHECKED' AND actor = 'judge'"));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE detail::text LIKE '%private words%'"));
    }
    private int count(String sql) { return db.sql(sql).query(Integer.class).single(); }
}
