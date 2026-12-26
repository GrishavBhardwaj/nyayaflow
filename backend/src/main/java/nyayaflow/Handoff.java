package nyayaflow;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The only way work reaches a model. It writes a job folder; the user runs the agent in Claude Code; the answer is
 * checked here before anything is stored. The app itself never holds or uses a Claude login.
 */
@Service
public class Handoff {
    static final String AGENT = "nyaya-extractor", PROVIDER = "claude-code", MODEL = "claude-sonnet-5-5"; // keep equal to the agent file
    private static final long MAX_ANSWER = 2_000_000;
    private static final Logger log = LoggerFactory.getLogger(Handoff.class);

    record Span(int pageNo, String spanKey, String text, String words) {}
    record Run(UUID id, UUID documentId, String jobFolder, String createdBy) {}
    static class Rejected extends Exception { Rejected(String m) { super(m); } }

    private final JdbcClient db;
    private final FileVault vault;
    private final Documents documents;
    private final Prompts prompts;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final Path jobs;
    private final TransactionTemplate tx;
    private final Schema schema;

    Handoff(JdbcClient db, FileVault vault, Documents documents, Prompts prompts, AuditLog audit, ObjectMapper json, App.Settings settings, TransactionTemplate tx) {
        this.db = db; this.vault = vault; this.documents = documents; this.prompts = prompts; this.audit = audit; this.json = json;
        this.jobs = settings.jobsDir(); this.tx = tx;
        schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(prompts.schema);
    }

    /** Writes one job folder for each document that is ready to be read. Returns how many. */
    public int prepareCase(String reference, UUID caseId, Security.User by) {
        List<UUID> ready = db.sql("SELECT id FROM document WHERE case_id = ? AND status IN ('OCR_DONE','AI_REJECTED') ORDER BY uploaded_at").param(caseId).query(UUID.class).list();
        ready.forEach(id -> prepare(reference, documents.find(id), by));
        return ready.size();
    }

    public void prepare(String reference, Documents.Doc doc, Security.User by) {
        UUID run = UUID.randomUUID();
        String folder = reference + "/" + doc.docType().toLowerCase().replace('_', '-') + "-" + run.toString().substring(0, 8);
        var type = prompts.types().get(doc.docType());
        String job = json.writerWithDefaultPrettyPrinter().writeValueAsString(orderedMap(
            "run_id", run, "agent", AGENT, "case", reference, "document_type", type.label(), "pages", doc.pageCount(), "synthetic", true,
            "fields", type.fields().stream().map(f -> orderedMap("key", f.key(), "label", f.label(), "type", f.type(), "once_per_cheque", f.perCheque())).toList()));
        String spans = json.writerWithDefaultPrettyPrinter().writeValueAsString(spans(doc.id()).stream().map(s -> orderedMap("id", s.spanKey(), "page", s.pageNo(), "text", s.text())).toList());
        Path dir = jobs.resolve(folder);
        try {
            tx.executeWithoutResult(_ -> {
                db.sql("INSERT INTO prompt_version (sha256, content) VALUES (?,?) ON CONFLICT DO NOTHING").params(prompts.fingerprint, prompts.content).update();
                db.sql("INSERT INTO agent_run (id, case_id, document_id, agent, provider, requested_model, prompt_sha256, input_sha256, job_folder, status, created_by) VALUES (?,?,?,?,?,?,?,?,?,'PREPARED',?)")
                    .params(run, doc.caseId(), doc.id(), AGENT, PROVIDER, MODEL, prompts.fingerprint, FileVault.sha256((job + spans + doc.sha256()).getBytes()), folder, by.id()).update();
                documents.setStatus(doc.id(), "AI_PREPARED", null);
                audit.add(by.username(), "AGENT_JOB_PREPARED", "agent_run", run, Map.of("agent", AGENT, "provider", PROVIDER, "requested_model", MODEL,
                    "prompt_sha256", prompts.fingerprint, "document", doc.id(), "source_sha256", doc.sha256()));
                try {
                    Files.createDirectories(dir);
                    Files.writeString(dir.resolve("instructions.md"), prompts.instructions);
                    Files.writeString(dir.resolve("schema.json"), prompts.schema);
                    Files.writeString(dir.resolve("spans.json"), spans);
                    for (int p = 1; p <= doc.pageCount(); p++) Files.write(dir.resolve("page-" + p + ".png"), vault.read(doc.id(), "page-" + p + ".png"));
                    Files.writeString(dir.resolve("job.json"), job); // last: its presence means the folder is complete
                } catch (IOException e) { throw new UncheckedIOException(e); }
            });
        } catch (RuntimeException e) { deleteFolder(dir); throw e; }
    }

    /** Looks for finished answers. Called every few seconds. */
    void importReady() {
        for (Run run : db.sql("SELECT r.id, r.document_id, r.job_folder, u.username AS created_by FROM agent_run r JOIN app_user u ON u.id = r.created_by WHERE r.status = 'PREPARED' AND r.document_id IS NOT NULL").query(Run.class).list()) {
            Path answer = jobs.resolve(run.jobFolder()).resolve("answer.json");
            try {
                if (!Files.isRegularFile(answer, LinkOption.NOFOLLOW_LINKS)) continue;
                if (Files.getLastModifiedTime(answer).toInstant().isAfter(Instant.now().minus(Duration.ofSeconds(2)))) continue; // still being written
                importAnswer(run, answer);
            } catch (IOException | RuntimeException e) { log.error("Could not import run {}", run.id(), e); }
        }
    }

    private void importAnswer(Run run, Path file) throws IOException {
        if (Files.size(file) > MAX_ANSWER) { reject(run, "", "The answer is too large"); return; }
        String raw = Files.readString(file);
        Path openedFile = file.resolveSibling("opened.log");
        String opened = Files.isRegularFile(openedFile, LinkOption.NOFOLLOW_LINKS) && Files.size(openedFile) < 200_000 ? Files.readString(openedFile).replace("\0", "") : null;
        try {
            JsonNode answer;
            try { answer = json.readTree(raw); } catch (JacksonException e) { throw new Rejected("The answer is not valid JSON"); }
            var errors = schema.validate(answer);
            if (!errors.isEmpty()) throw new Rejected("Wrong format: " + errors.stream().limit(3).map(Object::toString).reduce((a, b) -> a + "; " + b).orElse(""));
            Documents.Doc doc = documents.find(run.documentId());
            List<Object[]> rows = check(run, doc, answer);
            tx.executeWithoutResult(_ -> {
                for (Object[] r : rows)
                    db.sql("INSERT INTO extracted_field (document_id, agent_run_id, field_key, item, sort_no, label, data_type, value, verbatim, translation, page_no, box, location_source, text_check, value_check, note) VALUES (?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?)")
                        .params(r).update();
                finish(run, "IMPORTED", raw, opened, null);
                documents.setStatus(doc.id(), "TO_CONFIRM", null);
                audit.add("system", "AGENT_ANSWER_IMPORTED", "agent_run", run.id(), Map.of("output_sha256", FileVault.sha256(raw.getBytes()), "fields", rows.size(),
                    "files_opened_log", opened == null ? "missing" : FileVault.sha256(opened.getBytes())));
            });
            deleteFolder(file.getParent());
        } catch (Rejected e) { reject(run, raw, e.getMessage()); }
    }

    private void reject(Run run, String raw, String why) {
        tx.executeWithoutResult(_ -> {
            finish(run, "REJECTED", null, null, why);
            documents.setStatus(run.documentId(), "AI_REJECTED", why);
            audit.add("system", "AGENT_ANSWER_REJECTED", "agent_run", run.id(), Map.of("reason", why, "output_sha256", FileVault.sha256(raw.getBytes())));
        });
        deleteFolder(jobs.resolve(run.jobFolder()));
    }

    private void finish(Run run, String status, String output, String opened, String error) {
        int changed = db.sql("UPDATE agent_run SET status = ?, output = ?::jsonb, output_sha256 = ?, files_opened = ?, error = ?, finished_at = now() WHERE id = ? AND status = 'PREPARED'")
            .params(status, output, output == null ? null : FileVault.sha256(output.getBytes()), opened, error, run.id()).update();
        if (changed != 1) throw new IllegalStateException("Run already finished: " + run.id());
    }

    /** Turns a well-formed answer into rows, refusing anything that points at text that doesn't exist. */
    private List<Object[]> check(Run run, Documents.Doc doc, JsonNode answer) throws Rejected {
        Map<String, Span> spans = new LinkedHashMap<>();
        spans(doc.id()).forEach(s -> spans.put(s.spanKey(), s));
        Map<String, Prompts.Field> wanted = new LinkedHashMap<>();
        Map<String, Integer> order = new LinkedHashMap<>();
        for (var f : prompts.types().get(doc.docType()).fields()) { wanted.put(f.key(), f); order.put(f.key(), order.size()); }
        Set<String> seen = new HashSet<>();
        List<Object[]> rows = new ArrayList<>();
        for (JsonNode f : answer.get("fields")) {
            String key = f.get("key").asString();
            int item = f.get("item").asInt();
            var field = wanted.get(key);
            if (field == null) throw new Rejected("Unknown field: " + key);
            if (item > 1 && !field.perCheque()) throw new Rejected(key + " can only appear once");
            if (!seen.add(key + "#" + item)) throw new Rejected(key + " appears twice for the same item");
            String value = text(f, "value"), verbatim = text(f, "verbatim");
            Integer page = null;
            double[] box = null;
            String source = "NONE", textCheck = "NOT_CHECKED", valueCheck = "NOT_CHECKED";
            if (value != null) {
                if (!TextCheck.wellFormed(field.type(), value)) throw new Rejected(key + ": '" + value + "' is not a valid " + field.type().toLowerCase());
                if (verbatim == null) throw new Rejected(key + " has a value but no quote");
                if (f.get("page").isNull() || f.get("page").asInt() > doc.pageCount()) throw new Rejected(key + " has no valid page");
                page = f.get("page").asInt();
                List<Ocr.Word> words = new ArrayList<>();
                StringBuilder text = new StringBuilder();
                for (JsonNode s : f.get("span_ids")) {
                    Span span = spans.get(s.asString());
                    if (span == null) throw new Rejected(key + " cites a line that doesn't exist: " + s.asString());
                    if (span.pageNo() != page) throw new Rejected(key + " cites a line on another page");
                    words.addAll(json.readValue(span.words(), new TypeReference<List<Ocr.Word>>() {}));
                    text.append(span.text()).append(' ');
                }
                if (!words.isEmpty()) {
                    source = "OCR";
                    box = TextCheck.box(words, verbatim);
                    textCheck = TextCheck.quote(verbatim, text.toString());
                } else if (!f.get("box").isNull()) {
                    source = "AI_ESTIMATE";
                    box = json.convertValue(f.get("box"), double[].class);
                    if (!validBox(box)) throw new Rejected(key + " has an impossible position");
                }
                valueCheck = TextCheck.value(field.type(), value, verbatim);
            }
            rows.add(new Object[] {doc.id(), run.id(), key, item, item * 100 + order.get(key), field.label(), field.type(), value, verbatim, text(f, "translation"), page,
                box == null ? null : json.writeValueAsString(box), source, textCheck, valueCheck, text(f, "note")});
        }
        for (String key : wanted.keySet()) if (!seen.contains(key + "#1")) throw new Rejected("Missing field: " + key);
        for (JsonNode s : answer.get("suspicious_instructions"))
            for (JsonNode id : s.get("span_ids")) if (!spans.containsKey(id.asString())) throw new Rejected("A warning cites a line that doesn't exist: " + id.asString());
        return rows;
    }

    static boolean validBox(double[] b) {
        return b != null && b.length == 4 && b[0] >= 0 && b[1] >= 0 && b[2] <= 1 && b[3] <= 1 && b[0] < b[2] && b[1] < b[3];
    }

    private static String text(JsonNode f, String name) { return f.get(name).isNull() || f.get(name).asString().isBlank() ? null : f.get(name).asString().replace("\0", ""); }

    private List<Span> spans(UUID documentId) {
        return db.sql("SELECT p.page_no, s.span_key, s.text, s.words::text AS words FROM text_span s JOIN page p ON p.id = s.page_id WHERE p.document_id = ? ORDER BY p.page_no, s.line_no")
            .param(documentId).query(Span.class).list();
    }

    private static Map<String, Object> orderedMap(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Job folders hold unencrypted copies, so they go as soon as the answer has been dealt with. */
    void deleteFolder(Path dir) {
        if (!dir.normalize().startsWith(jobs.normalize()) || dir.normalize().equals(jobs.normalize()) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.toList()) Files.delete(f);
            Files.delete(dir);
        } catch (IOException e) { log.warn("Could not remove job folder {}", dir); }
    }
}
