package nyayaflow;

import com.fasterxml.jackson.annotation.JsonRawValue;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api")
public class Api {
    record Me(String username, String displayName, String role) {}
    record Court(String id, String name, String state, String highCourt, boolean aiViewVisible) {}
    record NewCase(@NotBlank @Pattern(regexp = "[A-Z0-9][A-Z0-9-]{2,39}") String reference, @NotBlank @Size(max = 200) String title, @NotBlank String courtId, @NotNull Boolean synthetic) {}
    record CaseRow(UUID id, String reference, String title, String courtName, int documents, int confirmed) {}
    record DocRow(UUID id, String docType, String originalName, int pageCount, String status, String statusDetail, int fields, int decided) {}
    record CaseView(CaseRow file, List<DocRow> documents) {}
    record PageRow(int pageNo, int width, int height) {}
    record FieldRow(UUID id, String fieldKey, int item, String label, String dataType, String value, String verbatim, String translation, Integer pageNo, @JsonRawValue String box,
                    String locationSource, String textCheck, String valueCheck, String note) {}
    record DecisionRow(UUID fieldId, int version, String decision, String value, Integer pageNo, @JsonRawValue String box, String confirmedBy, String confirmedAt) {}
    record DocView(DocRow document, String typeLabel, String caseReference, List<PageRow> pages, List<FieldRow> fields, List<DecisionRow> decisions, @JsonRawValue String warnings) {}
    record Decision(@NotBlank @Pattern(regexp = "CONFIRMED|CORRECTED|NOT_PRESENT") String decision, @Size(max = 2000) String value, Integer page, double[] box, @NotNull Integer afterVersion) {}

    private static final String CASES = """
        SELECT c.id, c.reference, c.title, t.name AS court_name, count(d.id)::int AS documents, (count(*) FILTER (WHERE d.status = 'CONFIRMED'))::int AS confirmed
        FROM case_file c JOIN court t ON t.id = c.court_id LEFT JOIN document d ON d.case_id = c.id %s GROUP BY c.id, t.name ORDER BY c.reference""";
    private static final String DOCS = """
        SELECT d.id, d.doc_type, d.original_name, d.page_count, d.status, d.status_detail,
          (SELECT count(*) FROM extracted_field f WHERE f.document_id = d.id)::int AS fields,
          (SELECT count(DISTINCT c.field_id) FROM field_confirmation c JOIN extracted_field f ON f.id = c.field_id WHERE f.document_id = d.id)::int AS decided
        FROM document d WHERE %s ORDER BY d.uploaded_at, d.id""";

    private final JdbcClient db;
    private final Documents documents;
    private final Handoff handoff;
    private final FileVault vault;
    private final AuditLog audit;
    private final Prompts prompts;
    private final ObjectMapper json;

    Api(JdbcClient db, Documents documents, Handoff handoff, FileVault vault, AuditLog audit, Prompts prompts, ObjectMapper json) {
        this.db = db; this.documents = documents; this.handoff = handoff; this.vault = vault; this.audit = audit; this.prompts = prompts; this.json = json;
    }

    @GetMapping("/health") Map<String, Object> health() { return Map.of("ok", db.sql("SELECT true").query(Boolean.class).single()); }
    @GetMapping("/csrf") @ResponseStatus(HttpStatus.NO_CONTENT) void csrf(CsrfToken token) { token.getToken(); }
    @GetMapping("/me") Me me(@AuthenticationPrincipal Security.User u) { return new Me(u.username(), u.displayName(), u.role()); }
    @GetMapping("/courts") List<Court> courts() { return db.sql("SELECT id, name, state, high_court, ai_view_visible FROM court ORDER BY name").query(Court.class).list(); }
    @GetMapping("/document-types") Collection<Prompts.DocType> types() { return prompts.types().values(); }
    @GetMapping("/cases") List<CaseRow> cases() { return db.sql(CASES.formatted("")).query(CaseRow.class).list(); }

    @PostMapping("/cases") @ResponseStatus(HttpStatus.CREATED) @Transactional
    Map<String, String> create(@Valid @RequestBody NewCase c, @AuthenticationPrincipal Security.User u) {
        if (!c.synthetic()) throw Problem.bad("This version accepts synthetic cases only");
        if (db.sql("SELECT count(*) FROM court WHERE id = ?").param(c.courtId()).query(Integer.class).single() == 0) throw Problem.bad("Choose a court");
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO case_file (id, reference, title, court_id, synthetic, created_by) VALUES (?,?,?,?,true,?)").params(id, c.reference(), c.title().strip(), c.courtId(), u.id()).update();
        audit.add(u.username(), "CASE_CREATED", "case", id, Map.of("reference", c.reference()));
        return Map.of("reference", c.reference());
    }

    @GetMapping("/cases/{reference}")
    CaseView view(@PathVariable String reference) {
        CaseRow c = findCase(reference);
        return new CaseView(c, db.sql(DOCS.formatted("d.case_id = ?")).param(c.id()).query(DocRow.class).list());
    }

    @PostMapping("/cases/{reference}/documents") @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> upload(@PathVariable String reference, @RequestParam String type, @RequestParam MultipartFile file, @AuthenticationPrincipal Security.User u) throws IOException {
        return Map.of("id", documents.upload(findCase(reference).id(), type, file.getOriginalFilename(), file.getBytes(), u));
    }

    @PostMapping("/cases/{reference}/prepare")
    Map<String, Integer> prepare(@PathVariable String reference, @AuthenticationPrincipal Security.User u) {
        CaseRow c = findCase(reference);
        return Map.of("prepared", handoff.prepareCase(c.reference(), c.id(), u));
    }

    @GetMapping("/documents/{id}")
    DocView document(@PathVariable UUID id) {
        DocRow d = db.sql(DOCS.formatted("d.id = ?")).param(id).query(DocRow.class).optional().orElseThrow(() -> Problem.missing("Document"));
        String ref = db.sql("SELECT c.reference FROM case_file c JOIN document d ON d.case_id = c.id WHERE d.id = ?").param(id).query(String.class).single();
        var pages = db.sql("SELECT page_no, width, height FROM page WHERE document_id = ? ORDER BY page_no").param(id).query(PageRow.class).list();
        var fields = db.sql("SELECT id, field_key, item, label, data_type, value, verbatim, translation, page_no, box::text AS box, location_source, text_check, value_check, note FROM extracted_field WHERE document_id = ? ORDER BY sort_no")
            .param(id).query(FieldRow.class).list();
        var decisions = db.sql("""
            SELECT c.field_id, c.version, c.decision, c.value, c.page_no, c.box::text AS box, u.display_name AS confirmed_by, c.confirmed_at::text AS confirmed_at
            FROM field_confirmation c JOIN extracted_field f ON f.id = c.field_id JOIN app_user u ON u.id = c.confirmed_by WHERE f.document_id = ? ORDER BY c.version DESC""").param(id).query(DecisionRow.class).list();
        String warnings = db.sql("SELECT (output->'suspicious_instructions')::text FROM agent_run WHERE document_id = ? AND status = 'IMPORTED'").param(id).query(String.class).optional().orElse("[]");
        return new DocView(d, prompts.types().get(d.docType()).label(), ref, pages, fields, decisions, warnings);
    }

    @GetMapping("/documents/{id}/pages/{no}")
    ResponseEntity<byte[]> page(@PathVariable UUID id, @PathVariable int no) {
        if (db.sql("SELECT count(*) FROM page WHERE document_id = ? AND page_no = ?").params(id, no).query(Integer.class).single() == 0) throw Problem.missing("Page");
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(vault.read(id, "page-" + no + ".png"));
    }

    /** One field per request, on purpose: there is no "confirm all". */
    @PostMapping("/fields/{id}/decisions") @ResponseStatus(HttpStatus.CREATED) @Transactional
    Map<String, Object> decide(@PathVariable UUID id, @Valid @RequestBody Decision d, @AuthenticationPrincipal Security.User u) {
        FieldRow f = db.sql("SELECT id, field_key, item, label, data_type, value, verbatim, translation, page_no, box::text AS box, location_source, text_check, value_check, note FROM extracted_field WHERE id = ? ")
            .param(id).query(FieldRow.class).optional().orElseThrow(() -> Problem.missing("Field"));
        UUID docId = db.sql("SELECT document_id FROM extracted_field WHERE id = ?").param(id).query(UUID.class).single();
        db.sql("SELECT id FROM document WHERE id = ? FOR UPDATE").param(docId).query(UUID.class).single();
        int current = db.sql("SELECT coalesce(max(version), 0) FROM field_confirmation WHERE field_id = ?").param(id).query(Integer.class).single();
        if (current != d.afterVersion()) throw Problem.conflict("Someone else has just decided this field. Reload the page.");
        boolean absent = d.decision().equals("NOT_PRESENT");
        String value = absent || d.value() == null ? null : d.value().strip();
        if (!absent) {
            if (value == null || !TextCheck.wellFormed(f.dataType(), value)) throw Problem.bad("Enter a valid " + f.dataType().toLowerCase());
            if (d.decision().equals("CONFIRMED") && !value.equals(f.value())) throw Problem.bad("A changed value must be saved as a correction");
            if (d.page() == null || !Handoff.validBox(d.box())) throw Problem.bad("Mark where this appears on the page");
            if (db.sql("SELECT count(*) FROM page WHERE document_id = ? AND page_no = ?").params(docId, d.page()).query(Integer.class).single() == 0) throw Problem.bad("That page doesn't exist");
        }
        db.sql("INSERT INTO field_confirmation (field_id, version, decision, value, page_no, box, confirmed_by) VALUES (?,?,?,?,?,?::jsonb,?)")
            .params(id, current + 1, d.decision(), value, absent ? null : d.page(), absent ? null : json.writeValueAsString(d.box()), u.id()).update();
        Map<String, Object> detail = new HashMap<>(Map.of("field", f.fieldKey(), "item", f.item(), "decision", d.decision(), "version", current + 1));
        detail.put("ai_value", f.value());
        detail.put("value", value);
        audit.add(u.username(), "FIELD_DECIDED", "field", id, detail);
        int open = db.sql("SELECT count(*) FROM extracted_field f WHERE f.document_id = ? AND NOT EXISTS (SELECT FROM field_confirmation c WHERE c.field_id = f.id)").param(docId).query(Integer.class).single();
        if (open == 0) documents.setStatus(docId, "CONFIRMED", null);
        return Map.of("version", current + 1, "remaining", open);
    }

    @GetMapping("/audit") Map<String, Object> auditLog() {
        Map<String, Object> m = new HashMap<>();
        m.put("entries", audit.latest(200));
        m.put("firstBroken", audit.firstBroken());
        return m;
    }

    private CaseRow findCase(String reference) {
        return db.sql(CASES.formatted("WHERE c.reference = ?")).param(reference).query(CaseRow.class).optional().orElseThrow(() -> Problem.missing("Case"));
    }
}
