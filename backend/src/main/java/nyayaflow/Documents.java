package nyayaflow;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Upload and text reading. */
@Service
public class Documents {
    public record Doc(UUID id, UUID caseId, String docType, String originalName, String mediaType, String sha256, int pageCount, String status, String statusDetail) {}

    private final JdbcClient db;
    private final FileVault vault;
    private final Ocr ocr;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final App.Settings settings;
    private final TransactionTemplate tx;
    private final Jobs.Queue queue;
    private final Prompts prompts;

    Documents(JdbcClient db, FileVault vault, Ocr ocr, AuditLog audit, ObjectMapper json, App.Settings settings, TransactionTemplate tx, @Lazy Jobs.Queue queue, Prompts prompts) {
        this.db = db; this.vault = vault; this.ocr = ocr; this.audit = audit; this.json = json; this.settings = settings; this.tx = tx; this.queue = queue; this.prompts = prompts;
    }

    public UUID upload(UUID caseId, String type, String name, byte[] data, Security.User by) {
        if (!prompts.types().containsKey(type)) throw Problem.bad("Choose a document type");
        if (db.sql("SELECT case_state(?)").param(caseId).query(String.class).single().equals("ACCEPTED")) throw Problem.conflict(Argue.held("ACCEPTED")); // before the file is written
        String media = Ocr.mediaType(data);
        if (media == null) throw Problem.bad("Upload a PDF, PNG or JPEG file");
        String hash = FileVault.sha256(data);
        if (db.sql("SELECT count(*) FROM document WHERE case_id = ? AND sha256 = ?").params(caseId, hash).query(Integer.class).single() > 0)
            throw Problem.conflict("This exact file is already in the case");
        String safeName = name == null ? "document" : name.replaceAll(".*[/\\\\]", "").replaceAll("\\p{Cntrl}", "");
        UUID id = UUID.randomUUID();
        vault.save(id, "original", data);
        tx.executeWithoutResult(_ -> {
            db.sql("INSERT INTO document (id, case_id, doc_type, original_name, media_type, sha256, size_bytes, status, uploaded_by) VALUES (?,?,?,?,?,?,?,'UPLOADED',?)")
                .params(id, caseId, type, safeName.substring(0, Math.min(200, safeName.length())), media, hash, data.length, by.id()).update();
            audit.add(by.username(), "DOCUMENT_UPLOADED", "document", id, Map.of("type", type, "sha256", hash));
        });
        queue.read(id);
        return id;
    }

    /** Runs in the background. Safe to repeat. */
    void readText(UUID id) {
        Doc doc = find(id);
        if (!doc.status().equals("UPLOADED")) return;
        List<Ocr.PageResult> pages;
        try {
            pages = ocr.read(vault.read(id, "original"), doc.mediaType(), settings.maxPages());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped while reading", e);
        } catch (IOException | RuntimeException e) {
            String why = e instanceof IOException && e.getMessage() != null ? e.getMessage() : "The file is damaged or not supported";
            tx.executeWithoutResult(_ -> {
                setStatus(id, "OCR_FAILED", why);
                audit.add("system", "OCR_FAILED", "document", id, Map.of("reason", why));
            });
            return;
        }
        for (var p : pages) vault.save(id, "page-" + p.no() + ".png", p.png());
        tx.executeWithoutResult(_ -> {
            for (var p : pages) {
                UUID pageId = UUID.randomUUID();
                db.sql("INSERT INTO page (id, document_id, page_no, width, height) VALUES (?,?,?,?,?)").params(pageId, id, p.no(), p.width(), p.height()).update();
                for (var l : p.lines())
                    db.sql("INSERT INTO text_span (page_id, span_key, line_no, text, words) VALUES (?,?,?,?,?::jsonb)")
                        .params(pageId, l.key(), l.no(), l.text(), json.writeValueAsString(l.words())).update();
            }
            db.sql("UPDATE document SET page_count = ? WHERE id = ?").params(pages.size(), id).update();
            setStatus(id, "OCR_DONE", null);
            audit.add("system", "OCR_DONE", "document", id, Map.of("pages", pages.size(), "engine", "tesseract eng+hin"));
        });
    }

    @Transactional(readOnly = true)
    public Doc find(UUID id) {
        return db.sql("SELECT id, case_id, doc_type, original_name, media_type, sha256, page_count, status, status_detail FROM document WHERE id = ?")
            .param(id).query(Doc.class).optional().orElseThrow(() -> Problem.missing("Document"));
    }

    void setStatus(UUID id, String status, String detail) {
        db.sql("UPDATE document SET status = ?, status_detail = ? WHERE id = ?").params(status, detail, id).update();
    }
}
