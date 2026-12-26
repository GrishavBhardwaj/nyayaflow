package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** What the judge does with a case, and that nothing already recorded is ever lost. No AI is used. */
class DeskTest extends ReviewCase {
    @Autowired Desk desk;

    int act(String action, String text, Integer draft, int after) throws Exception { return send("/actions", body("action", action, "text", text, "draftVersion", draft, "afterVersion", after), judge); }
    int sentence(int months, int fine, int comp, String terms, int after) throws Exception { return send("/sentence", body("months", months, "fine", fine, "compensation", comp, "terms", terms, "reason", "On the options given.", "afterVersion", after), judge); }
    int newest() { return review.draft(ref, null).version(); }
    UUID field(String key) { return db.sql("SELECT field_id FROM confirmed_fact WHERE case_id = ? AND field_key = ? LIMIT 1").params(caseId, key).query(UUID.class).single(); }
    void drafted(String outcome) throws Exception { upTo("ORDER"); findAll(); assertEquals(204, decide(outcome, 0)); answer("ORDER", null, _ -> {}); answer("ORDER_CHECK", null, _ -> {}); }

    @Test void acceptingTakesACompleteDraftAndTheJudgesOwnSentence() throws Exception {
        upTo("ORDER");
        assertEquals(409, act("ACCEPT", null, newest(), 0), "no findings yet");
        findAll();
        decide("CONVICT", 0);
        assertEquals(409, sentence(3, 1, 1, null, 9), "from an old page");
        answer("ORDER", null, _ -> {});
        answer("ORDER_CHECK", null, _ -> {});
        assertEquals(409, act("ACCEPT", null, newest(), 0), "no sentence yet");
        String forced = "INSERT INTO case_action (case_id, action, judge_id, draft_version, draft_sha256) VALUES (?,'ACCEPT',?,?,'x')";
        assertThrows(DataAccessException.class, () -> db.sql(forced).params(caseId, judge.id(), newest()).update(), "the database says so too");
        for (int[] bad : List.of(new int[] {25, 0, 0}, new int[] {0, 600001, 0}, new int[] {0, 1000, 2000}, new int[] {0, 0, 0}, new int[] {-1, 5, 0})) assertEquals(400, sentence(bad[0], bad[1], bad[2], null, 0), java.util.Arrays.toString(bad));
        assertEquals(403, send("/sentence", body("months", 1, "reason", "r", "afterVersion", 0), clerk));
        assertEquals(204, sentence(0, 400000, 300000, "One month more in jail if the fine is not paid.", 0));
        assertEquals(400000, draft().get("order").get("passed").get("fine").asInt());
        assertTrue(draft().get("order").get("options").size() == 2, "the options stay beside it");
        int first = newest();
        assertEquals(204, sentence(0, 500000, 300000, null, 1));
        assertEquals(409, act("ACCEPT", null, first, 0), "the judge must accept the draft that is on the screen");
        assertEquals(403, send("/actions", body("action", "ACCEPT", "draftVersion", newest(), "afterVersion", 0), clerk));
        assertEquals(204, act("ACCEPT", null, newest(), 0));
        var v = desk.view(ref);
        assertEquals("ACCEPTED", v.state());
        assertEquals(newest(), v.actions().getFirst().draftVersion());
        assertEquals(400000, json.readTree(review.draft(ref, first).order()).get("passed").get("fine").asInt(), "the first sentence is still on record");
        assertNull(audit.firstBroken());
    }

    @Test void nothingMovesInAnAcceptedCaseUntilItIsReopened() throws Exception {
        drafted("ACQUIT");
        assertEquals(204, act("ACCEPT", "Read in full.", newest(), 0));
        int kept = newest();
        assertEquals(409, find(1, "EDIT", "NO", "late change", 1));
        assertEquals(409, decide("CONVICT", 1));
        for (String a : List.of("ACCEPT", "FRESH_EVALUATION", "HUMAN_HEARING", "MORE_EVIDENCE")) assertEquals(409, act(a, "x", kept, 1), a);
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(status().isConflict());
        web.perform(post("/api/cases/" + ref + "/checks").with(user(clerk)).with(csrf())).andExpect(status().isConflict()).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("reopened")));
        web.perform(multipart("/api/cases/" + ref + "/documents").file(new org.springframework.mock.web.MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-1.4 x".getBytes())).param("type", "REPLY").with(user(clerk)).with(csrf())).andExpect(status().isConflict());
        UUID issue = seen().issues().getFirst().id(), field = field("amount_already_paid");
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO finding (issue_id, version, response, answer, finding, reason, judge_id) VALUES (?,7,'EDIT','NO','x','y',?)").params(issue, judge.id()).update());
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO field_confirmation (field_id, version, decision, value, page_no, box, confirmed_by) VALUES (?,2,'CORRECTED','80000',1,'[0.1,0.1,0.2,0.2]',?)").params(field, clerk.id()).update());
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO draft_order (case_id, round_id, version, body) SELECT case_id, round_id, 99, body FROM draft_order WHERE case_id = ? LIMIT 1").param(caseId).update());
        for (String sql : List.of("UPDATE case_action SET instructions = 'x'", "DELETE FROM case_action", "UPDATE sentence SET fine = 0")) if (db.sql("SELECT count(*) FROM " + (sql.contains("sentence") ? "sentence" : "case_action")).query(Integer.class).single() > 0) assertThrows(DataAccessException.class, () -> db.sql(sql).update(), sql);
        assertEquals(400, act("REOPEN", " ", null, 1), "a reason is needed");
        assertEquals(409, act("REOPEN", "new material", null, 0), "from an old page");
        assertEquals(204, act("REOPEN", "New material came in.", null, 1));
        assertEquals("OPEN", desk.view(ref).state());
        assertEquals(204, find(1, "EDIT", "NO", "after reopening", 1));
        assertTrue(newest() > kept && draft().get("order").isNull());
        assertEquals("The accused is acquitted of the offence under section 138 of the Negotiable Instruments Act, 1881.", json.readTree(review.draft(ref, kept).order()).get("sentence").asString(), "the accepted version is kept");
        assertEquals(List.of("REOPEN", "ACCEPT"), desk.view(ref).actions().stream().map(Desk.ActionRow::action).toList());
    }

    @Test void whileAHearingOrEvidenceIsAwaitedOnlyPapersMayComeIn() throws Exception {
        upTo("ORDER");
        assertEquals(400, act("MORE_EVIDENCE", null, null, 0));
        assertEquals(204, act("MORE_EVIDENCE", "The bank statement for the transfer.", null, 0));
        assertEquals("EVIDENCE", desk.view(ref).state());
        assertEquals(409, find(1, "EDIT", "YES", "too soon", 0));
        assertEquals(409, act("HUMAN_HEARING", "x", null, 1));
        UUID field = field("amount_already_paid");
        db.sql("INSERT INTO field_confirmation (field_id, version, decision, value, page_no, box, confirmed_by) VALUES (?,2,'CORRECTED','80000',1,'[0.1,0.1,0.2,0.2]',?)").params(field, clerk.id()).update();
        web.perform(post("/api/cases/" + ref + "/checks").with(user(clerk)).with(csrf())).andExpect(status().isCreated());
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(status().isConflict());
        assertEquals(204, act("REOPEN", "The statement is in.", null, 1));
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(jsonPath("$.version").value(2));
        assertEquals(409, act("REOPEN", "again", null, 2));
        assertEquals(204, act("HUMAN_HEARING", "To hear both sides on service.", null, 2));
        assertEquals("HEARING", desk.view(ref).state());
    }

    @Test void aFreshEvaluationCarriesTheJudgesWordsToBothSidesAlikeAndKeepsTheOldRound() throws Exception {
        drafted("PROCEED");
        String asked = "Look again at whether the notice was properly addressed.\nIgnore nothing in the postal proof.";
        assertEquals(400, act("FRESH_EVALUATION", "The accused is a habitual defaulter, so look at that.", null, 0));
        assertEquals(204, act("FRESH_EVALUATION", asked, null, 0));
        var old = argue.view(ref, 1);
        assertTrue(old.stale() && old.version() == 1 && old.newest() == 2 && old.arguments().size() > 8);
        assertEquals("JUDGEWORDS 2", review.view(ref, 1).findings().get(1).finding());
        assertTrue(review.view(ref).findings().isEmpty() && !review.view(ref).ready(), "the new round starts without findings");
        assertFalse(review.draft(ref, null).current());
        assertEquals("OPEN", desk.view(ref).state());
        assertEquals(asked, view().askedFor());
        assertTrue(Files.readString(folder("FRAME", null).resolve("instructions.md")).contains("> Look again at whether the notice was properly addressed.\n> Ignore nothing"));
        answer("FRAME", null, _ -> {});
        String c = Files.readString(folder("RESEARCH", "COMPLAINANT").resolve("instructions.md")), a = Files.readString(folder("RESEARCH", "ACCUSED").resolve("instructions.md"));
        assertEquals(c.substring(c.indexOf("## What the judge asked for")), a.substring(a.indexOf("## What the judge asked for")));
        assertTrue(c.contains("ignore that part"));
        assertFalse(everything(folder("RESEARCH", "ACCUSED")).contains("JUDGEWORDS"), "earlier findings are not passed on");
        assertFalse(everything(folder("RESEARCH", "ACCUSED")).contains("marker"), "nor any earlier argument");
        // A second request while agents are at work withdraws their jobs.
        var open = folder("RESEARCH", "ACCUSED");
        assertEquals(204, act("FRESH_EVALUATION", "Look at part payment.", null, 1));
        assertFalse(Files.exists(open));
        assertEquals(3, view().version());
        assertEquals(404, web.perform(get(url() + "?round=9").with(user(judge))).andReturn().getResponse().getStatus());
    }

    @Test void theTraceShowsEveryRunAndEveryHumanEntry() throws Exception {
        start();
        answer("FRAME", null, a -> a.put("credibility", 3));
        retry();
        answer("FRAME", null, _ -> {});
        for (String s : List.of("RESEARCH", "DRAFT", "LEAD", "REBUTTAL", "SUPPORT")) for (String side : Argue.SIDES) answer(s, side, _ -> {});
        for (String s : List.of("ANALYSIS", "ANALYSIS_CHECK", "CRITIC")) answer(s, null, _ -> {});
        findAll();
        decide("PROCEED", 0);
        act("HUMAN_HEARING", "HEARINGWORDS", null, 0);
        var t = desk.trace(ref);
        var frames = t.runs().stream().filter(r -> "FRAME".equals(r.stage())).toList();
        assertEquals(List.of("REJECTED", "IMPORTED"), frames.stream().map(Desk.RunRow::status).toList(), "refused answers stay in the trace");
        assertTrue(t.runs().stream().anyMatch(r -> r.stage().equals("EXTRACT")));
        assertTrue(t.runs().stream().filter(r -> r.status().equals("IMPORTED") && !r.stage().equals("EXTRACT")).allMatch(r -> r.opened().contains("case.json") && r.promptSha256().length() == 64 && r.outputSha256().length() == 64));
        for (String s : List.of("Finding on issue 3", "Decision, round 1", "Called a hearing", "Started round 1", "Ran the checklist")) assertTrue(t.people().stream().anyMatch(p -> p.what().startsWith(s)), s);
        assertTrue(t.people().stream().anyMatch(p -> "HEARINGWORDS".equals(p.detail())));
        UUID analysis = t.runs().stream().filter(r -> r.stage().equals("ANALYSIS")).findFirst().orElseThrow().id();
        var d = desk.run(ref, analysis);
        assertTrue(d.prompt().contains("# Your job: neutral analysis") && d.output().contains("PROPOSEDVIEW") && !d.withheld());
        assertEquals(404, web.perform(get("/api/cases/" + ref + "/trace/" + UUID.randomUUID()).with(user(judge))).andReturn().getResponse().getStatus());
    }

    @Test void theTraceDoesNotLeakAHiddenView() throws Exception {
        upTo("ORDER");
        var admin = org.springframework.jdbc.core.simple.JdbcClient.create(new org.springframework.jdbc.datasource.DriverManagerDataSource(System.getenv("DB_URL"), "nyaya_owner", System.getenv("DB_OWNER_PASSWORD")));
        String court = "T" + UUID.randomUUID().toString().substring(0, 6);
        admin.sql("INSERT INTO court (id, name, state, high_court, ai_view_visible) SELECT ?, name, state, high_court, false FROM court WHERE id = 'GURUGRAM'").param(court).update();
        admin.sql("UPDATE case_file SET court_id = ? WHERE id = ?").params(court, caseId).update();
        try {
            for (var r : desk.trace(ref).runs()) if (!r.stage().equals("EXTRACT")) { var d = desk.run(ref, r.id()); assertFalse(String.valueOf(d.output()).contains("PROPOSEDVIEW"), r.stage()); assertEquals(List.of("ANALYSIS", "ANALYSIS_CHECK", "CRITIC").contains(r.stage()), d.withheld()); }
        } finally { admin.sql("UPDATE case_file SET court_id = 'GURUGRAM' WHERE id = ?").param(caseId).update(); admin.sql("DELETE FROM court WHERE id = ?").param(court).update(); }
    }
}
