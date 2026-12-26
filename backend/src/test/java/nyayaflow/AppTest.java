package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Runs against a real Postgres: the guardrails live in the database, so a stand-in would prove nothing. */
@SpringBootTest
@AutoConfigureMockMvc
class AppTest {
    @Autowired MockMvc web;
    @Autowired JdbcClient db;
    @Autowired UserDetailsService users;
    @Autowired ObjectMapper json;
    @Autowired App.Settings settings;
    @Autowired FileVault vault;
    @Autowired Handoff handoff;
    @Autowired Documents documents;
    @Autowired AuditLog audit;
    @Autowired TransactionTemplate tx;

    Security.User clerk, judge;
    String ref;
    UUID caseId;

    @BeforeEach void newCase() throws Exception {
        clerk = (Security.User) users.loadUserByUsername("clerk");
        judge = (Security.User) users.loadUserByUsername("judge");
        ref = "T-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        send(post("/api/cases"), clerk, Map.of("reference", ref, "title", "A v. B", "courtId", "DELHI", "synthetic", true)).andExpect(status().isCreated());
        caseId = db.sql("SELECT id FROM case_file WHERE reference = ?").param(ref).query(UUID.class).single();
    }

    // ---- access ----

    @Test void signedOutPeopleSeeNothing() throws Exception {
        for (String path : List.of("/api/cases", "/api/audit", "/api/me", "/api/documents/" + UUID.randomUUID())) web.perform(get(path)).andExpect(status().isUnauthorized());
    }

    @Test void rolesAreEnforced() throws Exception {
        for (String name : List.of("judge", "lawyer", "admin")) {
            var u = (Security.User) users.loadUserByUsername(name);
            send(post("/api/cases"), u, Map.of("reference", "X-1234", "title", "t", "courtId", "DELHI", "synthetic", true)).andExpect(status().isForbidden());
            send(post("/api/fields/" + UUID.randomUUID() + "/decisions"), u, Map.of()).andExpect(status().isForbidden());
            web.perform(get("/api/audit").with(user(u))).andExpect(name.equals("admin") ? status().isOk() : status().isForbidden());
        }
        web.perform(get("/api/audit").with(user(clerk))).andExpect(status().isForbidden());
    }

    @Test void changesNeedACsrfToken() throws Exception {
        web.perform(post("/api/cases").with(user(clerk)).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    @Test void signInWorksAndFailuresAreLogged() throws Exception {
        web.perform(post("/api/login").with(csrf()).param("username", "clerk").param("password", settings.demoPassword())).andExpect(status().isNoContent());
        web.perform(post("/api/login").with(csrf()).param("username", "clerk").param("password", "wrong")).andExpect(status().isUnauthorized());
        assertTrue(audit.latest(50).stream().anyMatch(e -> e.action().equals("LOGIN_FAILED")));
    }

    // ---- synthetic only ----

    @Test void realCasesAreRefusedByAppAndDatabase() throws Exception {
        send(post("/api/cases"), clerk, Map.of("reference", "R-9999", "title", "t", "courtId", "DELHI", "synthetic", false)).andExpect(status().isBadRequest());
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO case_file (reference, title, court_id, synthetic, created_by) VALUES ('R-9998','t','DELHI',false,?)").param(clerk.id()).update());
    }

    // ---- audit log ----

    @Test void auditLogCannotBeChangedAndTamperingShows() {
        audit.add("test", "ONE", "x", "1", Map.of("text", "नमस्ते"));
        assertNull(audit.firstBroken());
        for (String sql : List.of("UPDATE audit_log SET actor = 'x'", "DELETE FROM audit_log", "TRUNCATE audit_log")) assertThrows(DataAccessException.class, () -> db.sql(sql).update());
        var owner = JdbcClient.create(new DriverManagerDataSource(System.getenv("DB_URL"), "nyaya_owner", System.getenv("DB_OWNER_PASSWORD")));
        assertThrows(DataAccessException.class, () -> owner.sql("UPDATE audit_log SET actor = 'x'").update(), "even the owner is stopped by the trigger");
        // Someone who removes the trigger still leaves a visible break. Rolled back afterwards.
        var ds = new DriverManagerDataSource(System.getenv("DB_URL"), "nyaya_owner", System.getenv("DB_OWNER_PASSWORD"));
        var ownerTx = new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        var inTx = JdbcClient.create(ds);
        ownerTx.executeWithoutResult(s -> {
            inTx.sql("ALTER TABLE audit_log DISABLE TRIGGER audit_frozen").update();
            inTx.sql("UPDATE audit_log SET actor = 'someone else' WHERE id = 2").update();
            assertEquals(2L, inTx.sql("SELECT audit_first_broken()").query(Long.class).single());
            s.setRollbackOnly();
        });
    }

    // ---- the judge decides ----

    @Test void onlyAJudgeRecordsFindingsOneAtATimeAndDraftsWait() {
        UUID one = issue(1), two = issue(2);
        assertThrows(DataAccessException.class, () -> finding(one, clerk), "not a judge");
        assertThrows(DataAccessException.class, () -> tx.executeWithoutResult(_ -> { finding(one, judge); finding(two, judge); }), "no bulk accept");
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO finding (issue_id, version, response, finding, reason, judge_id) VALUES (?,1,'AGREE','x',' ',?)").params(one, judge.id()).update(), "a reason is required");
        draft(1, null, null);
        assertThrows(DataAccessException.class, () -> draft(2, "[]", null));
        finding(one, judge);
        assertThrows(DataAccessException.class, () -> draft(2, null, "[]"), "one issue is still open");
        finding(two, judge);
        draft(2, "[]", "[]");
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE finding SET finding = 'y' WHERE issue_id = ?").param(one).update());
    }

    private UUID issue(int no) { return db.sql("INSERT INTO issue (case_id, issue_no, question) VALUES (?,?,'q') RETURNING id").params(caseId, no).query(UUID.class).single(); }
    private void finding(UUID issue, Security.User by) { db.sql("INSERT INTO finding (issue_id, version, response, finding, reason, judge_id) VALUES (?,1,'AGREE','f','r',?)").params(issue, by.id()).update(); }
    private void draft(int version, String findings, String order) { db.sql("INSERT INTO draft_order (case_id, version, body, findings_text, order_text) VALUES (?,?,'{}',?::jsonb,?::jsonb)").params(caseId, version, findings, order).update(); }

    // ---- uploads ----

    @Test void uploadsAreCheckedAndStoredEncrypted() throws Exception {
        String url = "/api/cases/" + ref + "/documents";
        web.perform(multipart(url).file(new MockMultipartFile("file", "a.pdf", "application/pdf", "<script>".getBytes())).param("type", "CHEQUE").with(user(clerk)).with(csrf())).andExpect(status().isBadRequest());
        web.perform(multipart(url).file(new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-x".getBytes())).param("type", "NOPE").with(user(clerk)).with(csrf())).andExpect(status().isBadRequest());
        var good = new MockMultipartFile("file", "..\\..\\evil/name.pdf", "application/pdf", ("%PDF-" + ref).getBytes());
        web.perform(multipart(url).file(good).param("type", "CHEQUE").with(user(clerk)).with(csrf())).andExpect(status().isCreated());
        web.perform(multipart(url).file(good).param("type", "CHEQUE").with(user(clerk)).with(csrf())).andExpect(status().isConflict());
        UUID id = db.sql("SELECT id FROM document WHERE case_id = ?").param(caseId).query(UUID.class).single();
        assertEquals("name.pdf", documents.find(id).originalName());
        assertFalse(new String(Files.readAllBytes(settings.filesDir().resolve(id.toString()).resolve("original"))).contains(ref));
        assertEquals("%PDF-" + ref, new String(vault.read(id, "original")));
        Files.copy(settings.filesDir().resolve(id.toString()).resolve("original"), settings.filesDir().resolve(id.toString()).resolve("page-1.png"));
        assertThrows(IllegalStateException.class, () -> vault.read(id, "page-1.png"), "a swapped file is noticed");
    }

    // ---- AI answers ----

    @Test void answersAreCheckedBeforeAnythingIsStored() throws Exception {
        Map<UUID, String> expected = new LinkedHashMap<>();
        expected.put(answer(_ -> {}), null);
        expected.put(answer(a -> field(a, 0).put("span_ids", List.of("p1-l99"))), "doesn't exist");
        expected.put(answer(a -> fields(a).removeLast()), "Missing field");
        expected.put(answer(a -> field(a, 2).put("value", "2026-02-30")), "not a valid date");
        expected.put(answer(a -> field(a, 0).put("key", "credibility_score")), "Unknown field");
        expected.put(answer(a -> a.put("honesty", 3)), "Wrong format");
        expected.put(answer(a -> fields(a).add(new LinkedHashMap<>(field(a, 0)))), "twice");
        expected.put(answer(a -> field(a, 0).put("page", 7)), "no valid page");
        expected.put(answerText("not json"), "not valid JSON");
        long end = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        while (System.nanoTime() < end && expected.keySet().stream().anyMatch(id -> documents.find(id).status().equals("AI_PREPARED"))) Thread.sleep(250);
        for (var e : expected.entrySet()) {
            var doc = documents.find(e.getKey());
            int stored = db.sql("SELECT count(*) FROM extracted_field WHERE document_id = ?").param(doc.id()).query(Integer.class).single();
            if (e.getValue() == null) { assertEquals("TO_CONFIRM", doc.status(), doc.statusDetail()); assertEquals(3, stored); }
            else { assertEquals("AI_REJECTED", doc.status()); assertTrue(doc.statusDetail().contains(e.getValue()), doc.statusDetail()); assertEquals(0, stored); }
        }
        assertFalse(Files.exists(settings.jobsDir().resolve(ref)) && Files.list(settings.jobsDir().resolve(ref)).findAny().isPresent(), "unencrypted job copies are removed");

        // ---- confirming, on the good one ----
        UUID good = expected.keySet().iterator().next();
        List<UUID> ids = db.sql("SELECT id FROM extracted_field WHERE document_id = ? ORDER BY sort_no").param(good).query(UUID.class).list();
        String url = "/api/fields/" + ids.getFirst() + "/decisions";
        assertEquals(0, facts(good), "nothing is a fact before a person decides");
        send(post(url), clerk, Map.of("decision", "CONFIRMED", "value", "Asha Verma", "afterVersion", 0)).andExpect(status().isBadRequest()); // no place
        Map<String, Object> place = Map.of("page", 1, "box", List.of(.1, .1, .3, .2));
        send(post(url), clerk, with(place, "decision", "CONFIRMED", "value", "Someone Else", "afterVersion", 0)).andExpect(status().isBadRequest());
        send(post(url), clerk, with(place, "decision", "CONFIRMED", "value", "Asha Verma", "afterVersion", 0)).andExpect(status().isCreated());
        send(post(url), clerk, with(place, "decision", "CORRECTED", "value", "Asha Varma", "afterVersion", 0)).andExpect(status().isConflict());
        send(post(url), clerk, with(place, "decision", "CORRECTED", "value", "Asha Varma", "afterVersion", 1)).andExpect(status().isCreated());
        assertEquals(1, facts(good));
        assertEquals("Asha Varma", db.sql("SELECT value FROM confirmed_fact WHERE field_id = ?").param(ids.getFirst()).query(String.class).single());
        assertThrows(DataAccessException.class, () -> db.sql("DELETE FROM field_confirmation WHERE field_id = ?").param(ids.getFirst()).update());
        for (UUID id : ids.subList(1, ids.size())) send(post("/api/fields/" + id + "/decisions"), clerk, Map.of("decision", "NOT_PRESENT", "afterVersion", 0)).andExpect(status().isCreated());
        assertEquals("CONFIRMED", documents.find(good).status());
        assertNull(audit.firstBroken());
    }

    private int facts(UUID doc) { return db.sql("SELECT count(*) FROM confirmed_fact WHERE document_id = ?").param(doc).query(Integer.class).single(); }

    private static Map<String, Object> with(Map<String, Object> base, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(base);
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked") private static List<Map<String, Object>> fields(Map<String, Object> a) { return (List<Map<String, Object>>) a.get("fields"); }
    private static Map<String, Object> field(Map<String, Object> a, int i) { return fields(a).get(i); }

    /** An affidavit with a correct answer, changed by the caller. */
    private UUID answer(Consumer<Map<String, Object>> change) throws Exception {
        Map<String, Object> a = new LinkedHashMap<>(Map.of("document_language", "en", "suspicious_instructions", List.of()));
        List<Map<String, Object>> f = new ArrayList<>();
        for (String[] x : new String[][] {{"deponent_name", "Asha Verma"}, {"deponent_capacity", "Complainant"}, {"affidavit_date", "2026-04-20", "20/04/2026"}}) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", x[0]); m.put("item", 1); m.put("value", x[1]); m.put("verbatim", x[x.length - 1]); m.put("translation", null);
            m.put("page", 1); m.put("span_ids", List.of("p1-l01")); m.put("box", null); m.put("note", null);
            f.add(m);
        }
        a.put("fields", f);
        change.accept(a);
        return answerText(json.writeValueAsString(a));
    }

    private UUID answerText(String text) throws Exception {
        UUID id = UUID.randomUUID(), page = UUID.randomUUID();
        db.sql("INSERT INTO document (id, case_id, doc_type, original_name, media_type, sha256, size_bytes, page_count, status, uploaded_by) VALUES (?,?,'AFFIDAVIT','a.pdf','application/pdf',?,1,1,'OCR_DONE',?)").params(id, caseId, id.toString(), clerk.id()).update();
        db.sql("INSERT INTO page (id, document_id, page_no, width, height) VALUES (?,?,1,100,100)").params(page, id).update();
        db.sql("INSERT INTO text_span (page_id, span_key, line_no, text, words) VALUES (?,'p1-l01',1,'I, Asha Verma, Complainant, 20/04/2026',?::jsonb)").params(page,
            "[{\"t\":\"I,\",\"b\":[0.1,0.1,0.12,0.2]},{\"t\":\"Asha\",\"b\":[0.13,0.1,0.2,0.2]},{\"t\":\"Verma,\",\"b\":[0.21,0.1,0.3,0.2]},{\"t\":\"Complainant,\",\"b\":[0.31,0.1,0.5,0.2]},{\"t\":\"20/04/2026\",\"b\":[0.51,0.1,0.7,0.2]}]").update();
        vault.save(id, "page-1.png", new byte[] {1});
        handoff.prepare(ref, documents.find(id), clerk);
        Path dir = settings.jobsDir().resolve(db.sql("SELECT job_folder FROM agent_run WHERE document_id = ?").param(id).query(String.class).single());
        assertTrue(Files.exists(dir.resolve("job.json")));
        Files.writeString(dir.resolve("answer.json"), text);
        return id;
    }

    private org.springframework.test.web.servlet.ResultActions send(MockHttpServletRequestBuilder request, Security.User as, Object body) throws Exception {
        return web.perform(request.with(user(as)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }
}
