package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Two teams kept apart, and every answer checked. No AI is used. */
class ArgueTest extends ArgueCase {
    // ---- the teams are kept apart ----

    @Test void neitherSideIsShownTheOthersWorkBeforeTheRebuttal() throws Exception {
        start();
        answer("FRAME", null, _ -> {});
        for (String stage : List.of("RESEARCH", "DRAFT", "LEAD")) {
            // The complainant finishes this step first, so its work exists when the accused's folder is made and read.
            answer(stage, "COMPLAINANT", _ -> {});
            assertFalse(everything(folder(stage, "ACCUSED")).contains("complainant" + stage.toLowerCase() + "marker"));
            for (String s : List.of("research", "draft", "lead")) assertFalse(everything(folder(stage, "ACCUSED")).contains("complainant" + s + "marker"), stage + " shows " + s);
            if (!stage.equals("LEAD")) for (String s : List.of("research", "draft", "lead")) assertFalse(everything(folder(next(stage), "COMPLAINANT")).contains("accused" + s + "marker"));
            else assertEquals("NONE", state("REBUTTAL", "COMPLAINANT"), "no rebuttal until both have finished");
            answer(stage, "ACCUSED", _ -> {});
        }
        for (String side : Argue.SIDES) {
            String all = everything(folder("REBUTTAL", side)), them = Argue.other(side).toLowerCase();
            assertTrue(all.contains(them + "leadmarker"), "the other side's final argument is there");
            assertFalse(all.contains(them + "researchmarker") || all.contains(them + "draftmarker"), "their notes and draft are not");
        }
        for (String side : Argue.SIDES) answer("REBUTTAL", side, _ -> {});
        var v = view();
        assertTrue(v.complete() && !v.stale());
        assertEquals(9, v.stages().stream().map(Argue.StageView::agentRef).filter(java.util.Objects::nonNull).distinct().count(), "nine steps, nine agents");
        assertTrue(v.stages().stream().filter(s -> !List.of("REBUTTAL", "SUPPORT").contains(s.stage()) && s.side() != null).allMatch(s -> s.usedWorkOf().stream().noneMatch(u -> u.startsWith(Argue.other(s.side())))));
        assertEquals(7, v.defences().stream().filter(d -> d.side().equals("ACCUSED")).count());
        assertEquals(List.of("ANSWERED"), v.defences().stream().filter(d -> d.side().equals("COMPLAINANT")).map(Argue.DefenceView::status).toList());
        assertTrue(v.claims().stream().allMatch(Argue.ClaimView::blocked), "nothing is cleared before the support check");
        assertTrue(v.citations().stream().allMatch(Argue.CiteView::ok), v.citations().toString());
        assertTrue(v.claims().stream().anyMatch(c -> "A1, A2".equals(c.answers())));
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(status().isConflict()); // already argued on these facts
        assertNull(audit.firstBroken());
    }
    static String next(String stage) { return Argue.STAGES.get(Argue.STAGES.indexOf(stage) + 1); }

    @Test void theDatabaseRefusesACrossover() throws Exception {
        upTo("LEAD");
        answer("LEAD", "COMPLAINANT", _ -> {});
        UUID accused = run("LEAD", "ACCUSED"), theirs = run("LEAD", "COMPLAINANT"), notes = run("RESEARCH", "COMPLAINANT");
        for (UUID u : List.of(theirs, notes)) assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO run_input (run_id, uses_run_id) VALUES (?,?)").params(accused, u).update());
        answer("LEAD", "ACCUSED", _ -> {});
        UUID rebuttal = run("REBUTTAL", "ACCUSED");
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO run_input (run_id, uses_run_id) VALUES (?,?)").params(rebuttal, notes).update(), "even then, only the final argument");
        UUID issue = view().issues().getFirst().id();
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO argument (issue_id, agent_run_id, side, is_rebuttal, text) VALUES (?,?,'ACCUSED',false,'again')").params(issue, accused).update(), "one final argument");
        for (String sql : List.of("UPDATE argument SET text = 'x'", "DELETE FROM defence", "UPDATE issue SET question = 'x'", "DELETE FROM run_input", "UPDATE analysis SET content = '{}'")) assertThrows(DataAccessException.class, () -> db.sql(sql).update(), sql);
    }
    UUID run(String stage, String side) { return db.sql("SELECT id FROM agent_run WHERE case_id = ? AND stage = ? AND side = ? ORDER BY created_at DESC LIMIT 1").params(caseId, stage, side).query(UUID.class).single(); }

    @Test void theGuardsRecordDecidesWhetherAnAnswerCounts() throws Exception {
        start();
        String agent = UUID.randomUUID().toString();
        Map<String, Consumer<List<String>>> bad = Map.of("no record", List::clear, "not given", l -> l.add("t " + agent + " Read opponent.json"), "More than one agent", l -> l.add("t someone-else Read case.json"), "did not read case.json", l -> l.removeIf(x -> x.endsWith("case.json")), "damaged", l -> l.add("rubbish"));
        for (var b : bad.entrySet()) {
            answer("FRAME", null, agent, b.getValue(), _ -> {});
            assertTrue(state("FRAME", null).startsWith("REJECTED") && state("FRAME", null).contains(b.getKey()), b.getKey() + ": " + state("FRAME", null));
            assertEquals(0, view().issues().size());
            web.perform(post(url() + "/retry").with(user(clerk)).with(csrf())).andExpect(jsonPath("$.prepared").value(1));
            assertTrue(Files.readString(folder("FRAME", null).resolve("job.json")).contains("an_earlier_answer_was_refused_because"));
        }
        answer("FRAME", null, agent, null, _ -> {});
        assertEquals("IMPORTED", state("FRAME", null));
        answer("RESEARCH", "ACCUSED", agent, null, _ -> {});
        assertTrue(state("RESEARCH", "ACCUSED").contains("already done another step"), "an agent that has seen one step may not do another");
        assertEquals("NONE", state("DRAFT", "ACCUSED"), "nothing moves on by itself after a refusal");
    }

    // ---- defences and issues ----

    @Test void everyDefenceAndEveryFailedCheckMustBeDealtWith() throws Exception {
        start();
        Map<String, Consumer<ObjectNode>> frames = Map.of("seven defences", a -> ((ArrayNode) issue(a, 1).get("defences")).remove(0), "no issue deals with it", a -> issue(a, 0).putArray("checks"), "Unknown label", a -> ((ArrayNode) issue(a, 0).get("facts")).add("F99"),
            "is not a question", a -> issue(a, 0).put("question", "The accused must pay the money."), "comments on a person", a -> issue(a, 0).put("why", "The accused is a habitual defaulter."), "Wrong format", a -> a.put("credibility", 3));
        for (var b : frames.entrySet()) refused("FRAME", null, b.getKey(), b.getValue());
        answer("FRAME", null, _ -> {});
        for (String side : Argue.SIDES) answer("RESEARCH", side, _ -> {});
        answer("DRAFT", "COMPLAINANT", _ -> {});
        Map<String, Consumer<ObjectNode>> drafts = Map.of("Missing: [SECURITY_CHEQUE]", a -> ((ArrayNode) a.get("defences")).remove(0), "no claim raises it", a -> ((ObjectNode) a.get("defences").get(0)).put("status", "ARGUED"),
            "marked as not supported", a -> ((ObjectNode) issue(a, 1).get("claims").get(0)).put("defence", "STOLEN_CHEQUE"), "must deal with issues", a -> ((ArrayNode) a.get("issues")).remove(3), "has no claims", a -> issue(a, 0).putArray("claims"));
        for (var b : drafts.entrySet()) refused("DRAFT", "ACCUSED", b.getKey(), b.getValue());
        answer("DRAFT", "ACCUSED", _ -> {});
        for (String side : Argue.SIDES) answer("LEAD", side, _ -> {});
        refused("REBUTTAL", "COMPLAINANT", "does not say whether it is answered", a -> a.putArray("defences"));
        refused("REBUTTAL", "COMPLAINANT", "no claim answers", a -> ((ObjectNode) issue(a, 0).get("claims").get(0)).putArray("answers").add("A2"));
        refused("REBUTTAL", "ACCUSED", "no claim A99", a -> ((ObjectNode) issue(a, 0).get("claims").get(0)).putArray("answers").add("A99"));
    }

    // ---- claims ----

    @Test void whatAClaimGetsWrongIsShownAndBlocksIt() throws Exception {
        upTo("LEAD");
        answer("LEAD", "ACCUSED", a -> {
            ArrayNode c = issue(a, 1).putArray("claims");
            claim(c, "The law presumes a debt.", "L2", "It shall be presumed that the drawer owes the money claimed");
            claim(c, "As held in Ramesh Traders v. Suresh Kumar, (2018) 7 SCC 412, the point is settled.", "L2", PRESUMED);
            claim(c, "Another passage says so.", "L99", PRESUMED);
            claim(c, "The money was repaid on 3 March 2024.", "F1", null);
            claim(c, "A sum of Rs. 7,77,777 was repaid.", "F1", null);
            claim(c, "The complainant is dishonest about the sale.", "F1", null);
            c = issue(a, 2).putArray("claims");
            claim(c, "The reply says Rs. 90,000 was already paid.", "F1", null); // in the record, so it stands
            claim(c, "Law without a quotation.", "L2", null);
        });
        assertEquals("IMPORTED", state("LEAD", "ACCUSED"), "bad claims are kept and shown, not hidden");
        var v = view();
        UUID two = v.issues().get(1).id(), three = v.issues().get(2).id();
        List<String> want = List.of("quoted words are not in this passage", "(2018) 7 SCC 412 is not in the library", "L99 is not among", "3 March 2024", "7,77,777", "honesty, character");
        var bad = claimsOf(v, two);
        for (int i = 0; i < want.size(); i++) { String p = problems(v, bad.get(i)); assertTrue(p.contains(want.get(i)), want.get(i) + ": " + p); }
        assertEquals("", problems(v, claimsOf(v, three).get(0)));
        assertTrue(problems(v, claimsOf(v, three).get(1)).contains("without quoting"));
        for (var c : bad) assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET blocked = false WHERE id = ?").param(c.id()).update());
        answer("LEAD", "COMPLAINANT", _ -> {});
        assertTrue(everything(folder("REBUTTAL", "COMPLAINANT")).contains("\"blocked\""), "the other side is told which claims failed");
        refusedSummary();
    }
    private void refusedSummary() throws Exception { assertTrue(ClaimCheck.problems("Paid on 4 May 2020.", ClaimCheck.known(List.of("2026-05-04"))).size() == 1); }
    List<Argue.ClaimView> claimsOf(Argue.View v, UUID issue) { var ids = v.arguments().stream().filter(a -> a.issueId().equals(issue) && a.side().equals("ACCUSED")).map(Argue.ArgumentView::id).toList(); return v.claims().stream().filter(c -> ids.contains(c.argumentId())).toList(); }
    static String problems(Argue.View v, Argue.ClaimView c) { return v.citations().stream().filter(k -> k.claimId().equals(c.id()) && !k.ok()).map(Argue.CiteView::problem).collect(Collectors.joining(" ")); }

    @Test void datesSumsAndRemarksAreReadCorrectly() {
        var known = ClaimCheck.known(List.of("2026-05-04", "a loan of Rs. 1,85,000 given on 5 September 2025", "₹1,85,000.50", "दुकान के माल का बकाया ७२,००० रुपये"));
        for (String ok : List.of("On 4 May 2026 the memo came.", "On May 4, 2026 it came.", "On 04/05/2026 it came.", "The loan of ₹1,85,000 was given on 5th September 2025.", "Rs 72,000 is claimed.", "Section 138 applies within 30 days.", "The accused has not shown a credible defence.", "The credibility of cheques matters.", "The two papers are inconsistent.", "The accused was credited with the sum."))
            assertEquals(List.of(), ClaimCheck.problems(ok, known), ok);
        for (String bad : List.of("On 5 May 2026 it came.", "On 05/04/2026 it came.", "The loan of ₹1,85,001 was given.", "The complainant is not credible.", "The accused was lying in the reply.", "She is likely to default again.", "The accused has a habitual pattern."))
            assertEquals(1, ClaimCheck.problems(bad, known).size(), bad);
    }

    // ---- who, when, and with what ----

    @Test void rolesFactsAndLawAreChecked() throws Exception {
        for (String name : List.of("lawyer", "admin")) web.perform(post(url()).with(user((Security.User) users.loadUserByUsername(name))).with(csrf())).andExpect(status().isForbidden());
        for (JsonNode part : List.of(defences().get("always"), defences().get("company"))) part.forEach(p -> assertNotNull(argue.passage(p.asString())));
        for (JsonNode d : defences().get("defences")) d.get("law").forEach(p -> assertNotNull(argue.passage(p.asString())));
        assertEquals(SEVEN, java.util.stream.StreamSupport.stream(defences().get("defences").spliterator(), false).map(d -> d.get("key").asString()).toList());
        start();
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(status().isConflict()); // still at work
        Path old = folder("FRAME", null);
        UUID field = db.sql("SELECT field_id FROM confirmed_fact WHERE case_id = ? AND field_key = 'amount_already_paid'").param(caseId).query(UUID.class).single();
        db.sql("INSERT INTO field_confirmation (field_id, version, decision, value, page_no, box, confirmed_by) VALUES (?,2,'CORRECTED','80000',1,'[0.1,0.1,0.2,0.2]',?)").params(field, clerk.id()).update();
        assertTrue(view().stale());
        web.perform(post(url() + "/retry").with(user(clerk)).with(csrf())).andExpect(status().isConflict());
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(status().isConflict()); // checklist first
        web.perform(post("/api/cases/" + ref + "/checks").with(user(clerk)).with(csrf())).andExpect(status().isCreated());
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(jsonPath("$.version").value(2));
        assertFalse(Files.exists(old), "the old folder is withdrawn");
        assertTrue(Files.readString(folder("FRAME", null).resolve("case.json")).contains("80,000") || Files.readString(folder("FRAME", null).resolve("case.json")).contains("80000"));
    }
    JsonNode defences() throws Exception { return json.readTree(Files.readString(settings.promptsDir().resolve("argue/defences.json"))); }

    /** Apart from the word for the side, and who raises or answers defences, both teams are told exactly the same. */
    @Test void instructionsAreCompleteAndAlikeForBothSides() {
        for (String stage : List.of("RESEARCH", "DRAFT", "LEAD", "REBUTTAL", "SUPPORT")) {
            List<String> plain = new ArrayList<>();
            for (String side : Argue.SIDES) {
                String text = argue.instructions(stage, side);
                assertFalse(text.contains("{{"), stage);
                assertTrue(stage.equals("SUPPORT") || text.contains("for the " + side.toLowerCase()), stage);
                plain.add(text.replace("complainant", "SIDE").replace("accused", "SIDE").split("\n## (The seven defences|Defences)|\nLeave `defences` empty")[0].strip());
            }
            assertEquals(plain.get(0), plain.get(1), stage);
        }
    }
}
