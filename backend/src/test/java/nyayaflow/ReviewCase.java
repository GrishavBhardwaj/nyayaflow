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

/** Adds what a judge does to the stand-in agents. */
abstract class ReviewCase extends ArgueCase {
    @Autowired Review review;
    @Autowired TransactionTemplate tx;

    Review.View seen() { return review.view(ref); }
    JsonNode draft() throws Exception { return json.readTree(json.writeValueAsString(review.draft(ref, null))); }
    int send(String path, Object body, Security.User who) throws Exception { return web.perform(post("/api/cases/" + ref + path).with(user(who)).with(csrf()).contentType("application/json").content(json.writeValueAsString(body))).andReturn().getResponse().getStatus(); }
    static Map<String, Object> body(Object... kv) { Map<String, Object> m = new LinkedHashMap<>(); for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]); return m; }
    int find(int no, String response, String answer, String text, int after) throws Exception { return send("/findings", body("issueId", seen().issues().get(no - 1).id(), "response", response, "answer", answer, "finding", text, "reason", "JUDGEREASON " + no, "afterVersion", after), judge); }
    void findAll() throws Exception { for (int n = 1; n <= 4; n++) assertEquals(204, find(n, "EDIT", "YES", "JUDGEWORDS " + n, 0)); }
    int decide(String outcome, int after) throws Exception { return send("/decision", body("outcome", outcome, "reason", "On the findings.", "afterVersion", after), judge); }
    static ObjectNode verdict(ObjectNode a, String claim) { for (JsonNode c : a.get("claims")) if (c.get("claim").asString().equals(claim)) return (ObjectNode) c; throw new AssertionError(claim); }
    Argue.ClaimView point(String side, String label) { var args = view().arguments().stream().filter(a -> a.side().equals(side)).map(Argue.ArgumentView::id).toList(); return view().claims().stream().filter(c -> c.label().equals(label) && args.contains(c.argumentId())).findFirst().orElseThrow(); }
}
