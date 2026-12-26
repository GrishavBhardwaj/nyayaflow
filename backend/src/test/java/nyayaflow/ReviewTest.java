package nyayaflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The source check, the analysis, the critic, the judge's findings and the draft. No AI is used. */
class ReviewTest extends ReviewCase {
    // ---- no finding before the judge ----

    @Test void noFindingAppearsBeforeTheJudgeRecordsIt() throws Exception {
        upTo("ANALYSIS");
        UUID first = seen().issues().getFirst().id();
        assertFalse(seen().ready());
        assertEquals(409, find(1, "EDIT", "YES", "too soon", 0));
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO finding (issue_id, version, response, answer, finding, reason, judge_id) VALUES (?,1,'EDIT','YES','x','y',?)").params(first, judge.id()).update(), "the database says so too");
        for (String s : List.of("ANALYSIS", "ANALYSIS_CHECK", "CRITIC")) answer(s, null, _ -> {});
        JsonNode d = draft();
        assertEquals(1, d.get("version").asInt());
        assertTrue(d.get("findings").isNull() && d.get("order").isNull());
        assertFalse(d.toString().contains("PROPOSEDVIEW"), "the AI's proposed view never goes into the draft");
        assertTrue(d.get("body").toString().contains("for_accused") && seen().claims().stream().anyMatch(c -> c.text().contains("PROPOSEDVIEW")));

        assertEquals(409, decide("ACQUIT", 0));
        assertEquals(403, send("/findings", body("issueId", first, "response", "AGREE", "reason", "r", "afterVersion", 0), clerk));
        assertEquals(400, send("/findings", body("issueId", first, "response", "AGREE", "reason", " ", "afterVersion", 0), judge));
        assertEquals(204, send("/findings", body("issueId", first, "response", "AGREE", "reason", "JUDGEREASON 1", "afterVersion", 0), judge));
        assertEquals("PROPOSEDVIEW 1 rests on the presumption.", seen().findings().getFirst().finding());
        assertEquals(409, find(1, "EDIT", "NO", "from an old page", 0));
        assertEquals(400, find(2, "DISAGREE", "YES", "same answer", 0));
        assertEquals(204, find(2, "DISAGREE", "NO", "JUDGEWORDS 2", 0));
        assertEquals(204, find(3, "EDIT", "YES", "JUDGEWORDS 3", 0));
        assertTrue(draft().get("findings").isNull(), "one issue is still open, so none is shown");
        assertEquals(1, draft().get("version").asInt());
        for (String sql : List.of("INSERT INTO draft_order (case_id, round_id, version, body, findings_text) SELECT case_id, round_id, 9, '{}', '[]' FROM draft_order WHERE case_id = ?", "INSERT INTO case_decision (round_id, version, outcome, reason, judge_id) SELECT round_id, 1, 'CONVICT', 'x', '" + judge.id() + "' FROM draft_order WHERE case_id = ?"))
            assertThrows(DataAccessException.class, () -> db.sql(sql).param(caseId).update(), sql);
        assertThrows(DataAccessException.class, () -> tx.executeWithoutResult(_ -> { for (int n = 2; n <= 3; n++) db.sql("INSERT INTO finding (issue_id, version, response, answer, finding, reason, judge_id) VALUES (?,5,'EDIT','YES','x','y',?)").params(seen().issues().get(n).id(), judge.id()).update(); }), "no bulk accept");
        assertEquals(204, find(4, "EDIT", "OPEN", "JUDGEWORDS 4", 0));
        d = draft();
        assertEquals(4, d.get("findings").size());
        assertEquals("JUDGEWORDS 4", d.get("findings").get(3).get("finding").asString());
        assertTrue(d.get("order").isNull());
        // A program cannot put words in the judge's mouth.
        String altered = d.get("findings").toString().replace("JUDGEWORDS 4", "The accused must pay");
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO draft_order (case_id, round_id, version, body, findings_text) SELECT case_id, round_id, 9, '{}', ?::jsonb FROM draft_order WHERE case_id = ? LIMIT 1").params(altered, caseId).update());
        assertThrows(AssertionError.class, () -> folder("ORDER", null), "no order is drafted until the judge decides the case");
    }

    @Test void theOrderFollowsTheJudgeAndFallsAwayWhenAFindingChanges() throws Exception {
        upTo("ORDER");
        findAll();
        assertEquals(400, decide("GUILTY", 0));
        assertEquals(204, decide("CONVICT", 0));
        var dir = folder("ORDER", null);
        assertFalse(everything(dir).contains("PROPOSEDVIEW"), "the drafter follows the judge, not the proposed view");
        assertTrue(everything(dir).contains("JUDGEWORDS 3") && Files.readString(dir.resolve("instructions.md")).contains("2 to 4 clearly different options"));
        refused("ORDER", null, "must begin from the judge's finding", a -> ((ArrayNode) issue(a, 1).get("reasons")).remove(0));
        refused("ORDER", null, "the largest fine is ₹6,00,000", a -> ((ObjectNode) a.get("options").get(0)).put("fine", 600001));
        refused("ORDER", null, "cannot be more than the fine", a -> ((ObjectNode) a.get("options").get(0)).put("fine", 1000));
        refused("ORDER", null, "jail, a fine, or both", a -> ((ObjectNode) a.get("options").get(0)).put("fine", 0));
        refused("ORDER", null, "at least two options", a -> a.putArray("options"));
        answer("ORDER", null, a -> { claim((ArrayNode) a.get("directions"), "The accused is likely to default again.", "J1", null).remove("defence"); claim((ArrayNode) a.get("directions"), "UNFAITHFUL to the finding.", "J2", null).remove("defence"); });
        assertTrue(draft().get("order").isNull(), "not before its sources are checked");
        answer("ORDER_CHECK", null, a -> { for (JsonNode c : a.get("claims")) if (c.get("cites").get(0).get("ref").asString().equals("J2") && Integer.parseInt(c.get("claim").asString().substring(1)) >= 12) ((ObjectNode) c).put("whole", false).put("reason", "It goes against the finding."); });
        JsonNode d = draft(), o = d.get("order");
        assertTrue(d.get("current").asBoolean());
        assertEquals("The accused is convicted of the offence under section 138 of the Negotiable Instruments Act, 1881.", o.get("sentence").asString());
        assertEquals(2, o.get("options").size());
        assertEquals(4, o.get("reasons").size());
        assertEquals(1, o.get("directions").size(), "the remark on a person and the unfaithful point are left out");
        assertEquals(2, o.get("left_out").asInt());

        int was = d.get("version").asInt();
        assertEquals(204, find(2, "EDIT", "NO", "CHANGED MIND", 1));
        d = draft();
        assertTrue(d.get("version").asInt() > was && d.get("order").isNull(), "the order goes when a finding under it changes");
        assertEquals("CHANGED MIND", d.get("findings").get(1).get("finding").asString());
        assertFalse(seen().decision().stands());
        assertFalse(review.draft(ref, was).current());
        assertEquals("JUDGEWORDS 2", json.readTree(review.draft(ref, was).findings()).get(1).get("finding").asString(), "old versions are kept");
        assertEquals(204, decide("PROCEED", 1));
        assertTrue(Files.readString(folder("ORDER", null).resolve("instructions.md")).contains("leave this empty"));
        refused("ORDER", null, "only to a conviction", a -> { ObjectNode x = ((ArrayNode) a.get("options")).addObject().put("title", "Fine only").put("months", 0).put("fine", 5).put("compensation", 0); for (String s : List.of("for", "against")) claim(x.putArray(s), "The law allows it.", "L2", PRESUMED).remove("defence"); });
        var open = folder("ORDER", null);
        assertEquals(204, find(1, "EDIT", "NO", "AGAIN", 1));
        assertFalse(Files.exists(open), "a job for a decision that no longer stands is withdrawn");
        for (String sql : List.of("UPDATE case_decision SET outcome = 'ACQUIT'", "DELETE FROM draft_order", "UPDATE order_part SET content = '{}'", "UPDATE critic_check SET ok = true")) assertThrows(DataAccessException.class, () -> db.sql(sql).update(), sql);
        assertNull(audit.firstBroken());
    }

    // ---- planted errors ----

    @Test void anUnsupportedPointIsBlockedUntilAPersonSettlesIt() throws Exception {
        upTo("SUPPORT");
        Map<String, Consumer<ObjectNode>> bad = Map.of("Not checked: [A1]", a -> ((ArrayNode) a.get("claims")).remove(0), "say why", a -> verdict(a, "A1").put("whole", false), "each of its own sources", a -> ((ObjectNode) verdict(a, "A1").get("cites").get(0)).put("ref", "F2"),
            "answered twice", a -> ((ArrayNode) a.get("claims")).add(verdict(a, "A1").deepCopy()), "Wrong format", a -> verdict(a, "A1").put("honesty_score", 3));
        for (var b : bad.entrySet()) refused("SUPPORT", "ACCUSED", b.getKey(), b.getValue());
        answer("SUPPORT", "ACCUSED", a -> { ((ObjectNode) verdict(a, "A1").get("cites").get(0)).put("supports", false).put("reason", "The passage reports what counsel argued."); verdict(a, "A2").put("whole", false).put("reason", "It says more than the paper."); });
        answer("SUPPORT", "COMPLAINANT", _ -> {});
        assertTrue(point("ACCUSED", "A1").blocked() && point("ACCUSED", "A2").blocked() && !point("ACCUSED", "A3").blocked() && !point("COMPLAINANT", "A1").blocked());
        JsonNode one = work(folder("ANALYSIS", null)).get("issues").get(0);
        assertEquals(3, one.get("accused").get("points_left_out").asInt() + one.get("accused").get("points").size());
        assertFalse(one.get("accused").toString().contains("\"AA1\""), "the analyst never sees a point that failed");
        UUID id = point("ACCUSED", "A1").id();
        assertEquals(409, send("/claims/" + id + "/support", body("reason", "too soon"), judge));
        for (String s : List.of("ANALYSIS", "ANALYSIS_CHECK", "CRITIC")) answer(s, null, _ -> {});
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE citation SET supports = 'YES' WHERE claim_id = ?").param(id).update(), "a program cannot change its mind");
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET whole = 'RESOLVED_BY_PERSON', blocked = false WHERE id = ?").param(id).update(), "nor speak for a person");
        // A2's sources each passed, so only the missing record of a person's decision stands in the way.
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE claim SET whole = 'RESOLVED_BY_PERSON', blocked = false WHERE id = ?").param(point("ACCUSED", "A2").id()).update(), "not on the point as a whole");
        assertThrows(DataAccessException.class, () -> db.sql("UPDATE citation SET supports = 'RESOLVED_BY_PERSON' WHERE claim_id = ?").param(id).update(), "nor on one source");
        assertEquals(403, send("/claims/" + id + "/support", body("reason", "r"), clerk));
        assertEquals(400, send("/claims/" + id + "/support", body("reason", ""), judge));
        int before = draft().get("version").asInt();
        assertEquals(204, send("/claims/" + id + "/support", body("reason", "The court adopts the argument in the next line."), (Security.User) users.loadUserByUsername("lawyer")));
        assertFalse(point("ACCUSED", "A1").blocked());
        assertTrue(point("ACCUSED", "A2").blocked(), "one at a time");
        assertEquals(before + 1, draft().get("version").asInt(), "the point is now in the draft");
        assertEquals(409, send("/claims/" + id + "/support", body("reason", "again"), judge));
    }

    @Test void aMisquotedSourceCannotBeWavedThrough() throws Exception {
        upTo("LEAD");
        answer("LEAD", "ACCUSED", a -> ((ObjectNode) issue(a, 1).get("claims").get(0).get("cites").get(0)).put("quote", "It shall be presumed that the drawer owes the money"));
        answer("LEAD", "COMPLAINANT", _ -> {});
        for (String side : Argue.SIDES) answer("REBUTTAL", side, _ -> {});
        UUID id = point("ACCUSED", "A3").id();
        assertFalse(work(folder("SUPPORT", "ACCUSED")).toString().contains("\"A3\""), "it has already failed");
        for (String side : Argue.SIDES) answer("SUPPORT", side, _ -> {});
        for (String s : List.of("ANALYSIS", "ANALYSIS_CHECK", "CRITIC")) answer(s, null, _ -> {});
        assertEquals(409, send("/claims/" + id + "/support", body("reason", "let it pass"), judge));
        assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO support_resolution (claim_id, reason, person) VALUES (?,'x',?)").params(id, judge.id()).update());
        assertFalse(draft().get("body").toString().contains("the drawer owes the money"));
    }

    @Test void plantedErrorsInTheAnalysisAreCaughtByCode() throws Exception {
        upTo("ANALYSIS");
        refused("ANALYSIS", null, "must deal with issues", a -> ((ArrayNode) a.get("issues")).remove(0));
        refused("ANALYSIS", null, "no point CA99", a -> ((ArrayNode) issue(a, 0).get("law").get(0).get("uses")).add("CA99"));
        refused("ANALYSIS", null, "7,77,777", a -> ((ArrayNode) issue(a, 0).get("open_questions")).add("Was Rs 7,77,777 paid?"));
        refused("ANALYSIS", null, "Wrong format", a -> ((ObjectNode) issue(a, 0).get("view")).put("confidence", 90));
        answer("ANALYSIS", null, a -> {
            ArrayNode law = (ArrayNode) issue(a, 0).get("law");
            use(claim(law, "This court finds that the accused is guilty.", "L2", PRESUMED));
            use(claim(law, "The accused is a habitual defaulter.", "F1", null));
            use(claim(law, "Rs 5,55,555 is still unpaid.", "F1", null));
        });
        answer("ANALYSIS_CHECK", null, _ -> {});
        answer("CRITIC", null, _ -> {});
        var cites = seen().citations();
        var blocked = seen().claims().stream().filter(Argue.ClaimView::blocked).toList();
        assertEquals(3, blocked.size());
        for (String why : List.of("Only the judge decides", "honesty, character", "5,55,555")) assertTrue(cites.stream().anyMatch(k -> k.problem() != null && k.problem().contains(why)), why);
        for (String s : List.of("guilty", "habitual", "5,55,555")) assertFalse(draft().toString().contains(s), s);
    }

    @Test void theCriticBlocksWhatItFaultsAndMayNotStaySilent() throws Exception {
        upTo("CRITIC");
        refused("CRITIC", null, "Defence given twice", a -> ((ObjectNode) a.get("defences").get(0)).put("key", "NO_DEBT"));
        refused("CRITIC", null, "must deal with issues", a -> ((ArrayNode) a.get("issues")).remove(0));
        refused("CRITIC", null, "must name a point", a -> note(a, "UNSUPPORTED", null, null));
        refused("CRITIC", null, "missed defence must be named", a -> note(a, "MISSED_DEFENCE", null, null));
        answer("CRITIC", null, a -> {
            note(a, "WRONG_CITATION", "AA1", null); note(a, "UNSUPPORTED", "N4", null); note(a, "MISSED_DEFENCE", null, "NOTICE_NOT_SERVED"); note(a, "MISSED_ARGUMENT", null, null);
            ((ObjectNode) a.get("defences").get(5)).put("ok", false).put("reason", "The notice came back unclaimed.");
        });
        var v = seen();
        assertEquals(List.of("WRONG_CITATION", "UNSUPPORTED", "MISSED_DEFENCE", "MISSED_ARGUMENT"), v.notes().stream().map(Review.NoteRow::kind).toList());
        assertTrue(point("ACCUSED", "A1").blocked() && point("ACCUSED", "A1").wholeNote().startsWith("Critic: "));
        assertEquals(1, v.checks().stream().filter(c -> !c.ok()).count());
        // The only reason for the proposed view on issue 1 has fallen, so the judge cannot simply agree.
        assertEquals("N4", v.claims().stream().filter(c -> c.part().equals("VIEW")).findFirst().orElseThrow().label());
        assertEquals(409, find(1, "AGREE", null, null, 0));
        assertEquals(204, find(1, "EDIT", "YES", "My own words.", 0));
    }
    static void note(ObjectNode a, String kind, String claim, String defence) { ObjectNode n = ((ArrayNode) a.get("notes")).addObject().put("kind", kind).put("claim", claim).put("defence", defence).put("text", "The source does not say this."); n.putNull("issue_no"); n.putArray("refs").add("F1"); }

    // ---- order of steps, and the court's setting ----

    @Test void stepsMayUseOnlyWhatComesBeforeThem() throws Exception {
        upTo("CRITIC");
        UUID critic = id("CRITIC"), analysis = id("ANALYSIS"), check = id("ANALYSIS_CHECK"), research = id("RESEARCH");
        for (UUID[] p : List.of(new UUID[] {critic, research}, new UUID[] {check, critic}, new UUID[] {analysis, check}, new UUID[] {id("REBUTTAL"), analysis})) assertThrows(DataAccessException.class, () -> db.sql("INSERT INTO run_input (run_id, uses_run_id) VALUES (?,?)").params(p[0], p[1]).update());
        assertEquals(java.util.Set.of("COMPLAINANT LEAD", "COMPLAINANT REBUTTAL", "ACCUSED LEAD", "ACCUSED REBUTTAL", "COMPLAINANT SUPPORT", "ACCUSED SUPPORT", "FRAME"), java.util.Set.copyOf(view().stages().stream().filter(s -> s.stage().equals("ANALYSIS")).findFirst().orElseThrow().usedWorkOf()));
        var texts = new ArrayList<String>();
        for (String s : List.of("support", "analysis", "critic", "order")) texts.add(Files.readString(settings.promptsDir().resolve("argue/" + s + ".md")));
        assertTrue(texts.stream().noneMatch(t -> t.toLowerCase().contains("score")));
        for (JsonNode part : argue.orderRules()) for (String k : List.of("both", "new", "old")) part.get(k).forEach(p -> assertNotNull(argue.passage(p.asString())));
    }
    UUID id(String stage) { return db.sql("SELECT id FROM agent_run WHERE case_id = ? AND stage = ? ORDER BY created_at DESC LIMIT 1").params(caseId, stage).query(UUID.class).single(); }

    @Test void aCourtCanHideTheProposedViewUntilTheJudgeHasDecided() throws Exception {
        upTo("ORDER");
        // The app cannot change this setting, so the test uses a transaction as the owner would.
        var owner = new org.springframework.jdbc.datasource.DriverManagerDataSource(System.getenv("DB_URL"), "nyaya_owner", System.getenv("DB_OWNER_PASSWORD"));
        var admin = org.springframework.jdbc.core.simple.JdbcClient.create(owner);
        String court = "T" + UUID.randomUUID().toString().substring(0, 6);
        admin.sql("INSERT INTO court (id, name, state, high_court, ai_view_visible) SELECT ?, name, state, high_court, false FROM court WHERE id = 'GURUGRAM'").param(court).update();
        UUID before = db.sql("SELECT id FROM case_file WHERE id = ?").param(caseId).query(UUID.class).single();
        admin.sql("UPDATE case_file SET court_id = ? WHERE id = ?").params(court, before).update();
        try {
            var v = review.view(ref);
            assertFalse(json.writeValueAsString(v).contains("PROPOSEDVIEW"));
            assertTrue(v.analysis().stream().allMatch(a -> a.answer() == null));
        } finally { admin.sql("UPDATE case_file SET court_id = 'GURUGRAM' WHERE id = ?").param(before).update(); admin.sql("DELETE FROM court WHERE id = ?").param(court).update(); }
    }

    @Test void wordsThatDecideTheCaseAreCaughtButTalkOfTheLawIsNot() {
        var none = ClaimCheck.known(List.of());
        for (String bad : List.of("This court finds the debt proved.", "The accused is guilty.", "The accused stands convicted.", "We hold that the notice was served.")) assertEquals(1, ClaimCheck.problems(bad, none).size(), bad);
        for (String ok : List.of("If the accused is convicted, the court may award compensation.", "Rangappa holds that the presumption covers the debt.", "The High Court found the notice bad.", "The question is whether the accused is guilty.", "The court may convict only on evidence.")) assertEquals(List.of(), ClaimCheck.problems(ok, none), ok);
    }
}
