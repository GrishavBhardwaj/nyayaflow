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

/** A checked case and stand-in agents that answer from their job folders, honestly or badly. No AI is used. */
@SpringBootTest
@AutoConfigureMockMvc
abstract class ArgueCase {
    @Autowired MockMvc web;
    @Autowired JdbcClient db;
    @Autowired UserDetailsService users;
    @Autowired ObjectMapper json;
    @Autowired Argue argue;
    @Autowired AuditLog audit;
    @Autowired App.Settings settings;
    Security.User clerk, judge;
    String ref;
    UUID caseId;

    /** GG-2026-006: part payment claimed, notice unclaimed. Checked and ready to argue. */
    @BeforeEach void aCheckedCase() throws Exception {
        clerk = (Security.User) users.loadUserByUsername("clerk");
        judge = (Security.User) users.loadUserByUsername("judge");
        ref = "T-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        caseId = db.sql("INSERT INTO case_file (reference, title, court_id, synthetic, created_by) VALUES (?,'t','GURUGRAM',true,?) RETURNING id").params(ref, clerk.id()).query(UUID.class).single();
        web.perform(post(url()).with(user(clerk)).with(csrf())).andExpect(status().isConflict()); // no checklist yet
        ChecklistTest.store(db, caseId, clerk, json.readTree(Files.readString(ChecklistTest.CASES.resolve("GG-2026-006/case.json"))));
        web.perform(post("/api/cases/" + ref + "/checks").with(user(clerk)).with(csrf())).andExpect(status().isCreated());
    }
    String url() { return "/api/cases/" + ref + "/arguments"; }
    void start() throws Exception { web.perform(post(url()).with(user(judge)).with(csrf())).andExpect(status().isCreated()); }
    Argue.View view() { return argue.view(ref); }
    String state(String stage, String side) { return view().stages().stream().filter(s -> s.stage().equals(stage) && java.util.Objects.equals(s.side(), side)).map(s -> s.status() + (s.error() == null ? "" : " " + s.error())).findFirst().orElse("NONE"); }

    Path folder(String stage, String side) {
        return db.sql("SELECT job_folder FROM agent_run WHERE case_id = ? AND stage = ? AND side IS NOT DISTINCT FROM ? AND status = 'PREPARED'").params(caseId, stage, side).query(String.class).optional().map(f -> settings.jobsDir().resolve(f)).orElseThrow(() -> new AssertionError("no " + side + " " + stage + " folder: " + view().stages()));
    }
    static String everything(Path dir) throws Exception { try (var l = Files.list(dir)) { StringBuilder b = new StringBuilder(); for (Path p : l.sorted().toList()) b.append(Files.readString(p)); return b.toString(); } }

    /** Leaves an answer and the guard's record, as a fresh agent would. */
    void answer(String stage, String side, Consumer<ObjectNode> change) throws Exception { answer(stage, side, UUID.randomUUID().toString(), null, change); }
    void answer(String stage, String side, String agent, Consumer<List<String>> logChange, Consumer<ObjectNode> change) throws Exception {
        Path dir = folder(stage, side);
        ObjectNode a = honest(dir, stage, side);
        change.accept(a);
        List<String> log = new ArrayList<>();
        try (var l = Files.list(dir)) { for (Path p : l.toList()) log.add("2026-12-23T00:00:00.0000000Z " + agent + " Read " + p.getFileName()); }
        log.add("2026-12-23T00:00:01.0000000Z " + agent + " Write answer.json");
        if (logChange != null) logChange.accept(log);
        if (!log.isEmpty()) Files.writeString(dir.resolve("opened.log"), "\uFEFF" + String.join("\r\n", log) + "\r\n");
        Files.writeString(dir.resolve("answer.json"), json.writeValueAsString(a));
        Files.setLastModifiedTime(dir.resolve("answer.json"), FileTime.from(Instant.now().minusSeconds(10)));
        argue.importReady();
        for (int i = 0; i < 100 && Files.exists(dir); i++) Thread.sleep(100); // the app's own timer may have got there first
        assertFalse(Files.exists(dir), "the folder is removed once dealt with");
    }

    static final List<String> SEVEN = List.of("SECURITY_CHEQUE", "NO_DEBT", "SIGNATURE_DISPUTED", "STOLEN_CHEQUE", "PART_PAYMENT", "NOTICE_NOT_SERVED", "TIME_BARRED_DEBT");
    static final String PRESUMED = "It shall be presumed, unless the contrary is proved";

    ObjectNode honest(Path dir, String stage, String side) throws Exception {
        ObjectNode a = json.createObjectNode();
        ArrayNode issues = a.putArray("issues");
        if (stage.endsWith("_CHECK") || stage.equals("SUPPORT")) {
            ArrayNode c = json.createObjectNode().putArray("claims");
            for (JsonNode x : work(dir).get("claims")) {
                ObjectNode v = c.addObject().put("claim", x.get("claim").asString());
                ArrayNode k = v.putArray("cites");
                java.util.Set<String> once = new java.util.HashSet<>();
                for (JsonNode y : x.get("cites")) if (once.add(y.get("ref").asString())) k.addObject().put("ref", y.get("ref").asString()).put("supports", true).put("reason", "");
                v.put("whole", true).put("reason", "");
            }
            ObjectNode all = json.createObjectNode();
            all.set("claims", c);
            return all;
        }
        JsonNode file = json.readTree(Files.readString(dir.resolve("case.json")));
        String mark = side == null ? "" : (side + stage).toLowerCase() + "marker";
        if (stage.equals("FRAME")) {
            for (int n = 1; n <= 4; n++) {
                ObjectNode i = issues.addObject().put("no", n).put("question", "Is point " + n + " made out on this record?").put("why", "It arises here.");
                i.putArray("facts").add("F1");
                ArrayNode c = i.putArray("checks");
                if (n == 1) file.get("checks").forEach(x -> c.add(x.get("ref").asString()));
                ArrayNode d = i.putArray("defences");
                if (n == 2) SEVEN.forEach(d::add);
                i.putArray("searches").add("part payment before presentation");
            }
            return a;
        }
        for (JsonNode issue : json.readTree(Files.readString(dir.resolve("issues.json")))) {
            int n = issue.get("no").asInt();
            ObjectNode i = issues.addObject().put("no", n);
            switch (stage) {
                case "ANALYSIS" -> {
                    for (String part : List.of("for_complainant", "for_accused", "law")) use(claim(i.putArray(part), "The law presumes a debt. " + part, "L2", PRESUMED));
                    i.putArray("open_questions").add("When was the transfer made?");
                    ArrayNode r = i.putObject("view").put("answer", n == 4 ? "OPEN" : "YES").putArray("reasons");
                    use(claim(r, "PROPOSEDVIEW " + n + " rests on the presumption.", "L2", PRESUMED));
                }
                case "CRITIC" -> i.put("ok", true).put("reason", "Fair to both sides.");
                case "ORDER" -> { ArrayNode r = i.putArray("reasons"); claim(r, "The finding on this issue carries the result.", "J" + n, null).remove("defence"); claim(r, "The law presumes a debt.", "L2", PRESUMED).remove("defence"); }
                case "RESEARCH" -> { i.putArray("law").addObject().put("ref", "L2").put("why", mark); i.putArray("facts").addObject().put("ref", "F1").put("why", mark); i.putArray("gaps"); }
                case "REBUTTAL" -> { ArrayNode c = i.putArray("claims"); if (n == 1) { ObjectNode x = claim(c, "That point does not follow. " + mark, "F1", null); x.remove("defence"); x.putArray("answers").add("A1").add("A2"); } }
                default -> {
                    i.put("stance", "ARGUES").put("summary", "Our position. " + mark);
                    ArrayNode c = i.putArray("claims");
                    ObjectNode x = claim(c, "The law presumes a debt. " + mark, "L2", PRESUMED);
                    if (side.equals("ACCUSED") && n == 1) x.put("defence", "PART_PAYMENT");
                    claim(c, "The complaint says so.", "F1", null);
                    i.putArray("gaps").add("No receipt");
                }
            }
        }
        if (stage.equals("ANALYSIS")) return a;
        if (stage.equals("CRITIC")) { a.putArray("notes"); ArrayNode d = a.putArray("defences"); for (String k : SEVEN) d.addObject().put("key", k).put("ok", true).put("reason", "Dealt with."); return a; }
        if (stage.equals("ORDER")) {
            ArrayNode f = a.putArray("facts"), d = a.putArray("directions"), o = a.putArray("options");
            for (int n = 0; n < 3; n++) claim(f, "The complaint says so.", "F1", null).remove("defence");
            claim(d, "This follows from the finding.", "J1", null).remove("defence");
            if (work(dir).has("limits")) for (int n = 1; n <= 2; n++) {
                ObjectNode x = o.addObject().put("title", "Fine only, option " + n).put("months", 0).put("fine", 300000 * n).put("compensation", 300000);
                claim(x.putArray("for"), "The law allows it.", "L2", PRESUMED).remove("defence");
                claim(x.putArray("against"), "The law presumes only.", "L2", PRESUMED).remove("defence");
            }
            return a;
        }
        if (stage.equals("RESEARCH")) a.putArray("searches").add("burden of proof");
        ArrayNode d = stage.equals("RESEARCH") ? null : a.putArray("defences");
        if (side.equals("ACCUSED") && (stage.equals("DRAFT") || stage.equals("LEAD"))) for (String k : SEVEN) d.addObject().put("key", k).put("status", k.equals("PART_PAYMENT") ? "ARGUED" : "NOT_SUPPORTED").put("issue_no", 1).put("reason", "The reply says so, or nothing does.");
        if (side.equals("COMPLAINANT") && stage.equals("REBUTTAL")) d.addObject().put("key", "PART_PAYMENT").put("answered", true).put("reason", "See the claim.");
        return a;
    }
    JsonNode work(Path dir) throws Exception { return json.readTree(Files.readString(dir.resolve("work.json"))); }
    static void use(ObjectNode c) { c.remove("defence"); c.putArray("uses"); }
    static ObjectNode claim(ArrayNode to, String text, String ref, String quote) { ObjectNode c = to.addObject().put("text", text).putNull("defence"); c.putArray("cites").addObject().put("ref", ref).put("quote", quote); return c; }
    static ObjectNode issue(ObjectNode a, int i) { return (ObjectNode) a.get("issues").get(i); }

    void upTo(String stage) throws Exception {
        start();
        for (String s : Argue.STAGES) { if (s.equals(stage)) return; if (Argue.NEUTRAL.contains(s)) answer(s, null, _ -> {}); else for (String side : Argue.SIDES) answer(s, side, _ -> {}); }
    }
    void retry() throws Exception { web.perform(post(url() + "/retry").with(user(clerk)).with(csrf())).andExpect(status().isOk()); }
    void refused(String stage, String side, String why, Consumer<ObjectNode> change) throws Exception {
        answer(stage, side, change);
        assertTrue(state(stage, side).startsWith("REJECTED") && state(stage, side).contains(why), why + ": " + state(stage, side));
        retry();
    }
}
