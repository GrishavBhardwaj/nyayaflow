package nyayaflow;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Adds to the append-only, hash-chained log. The database fills in the number, time and hashes. */
@Component
public class AuditLog {
    public record Entry(long id, String at, String actor, String action, String entity, String entityId, String detail, String hash) {}

    private final JdbcClient db;
    private final ObjectMapper json;

    AuditLog(JdbcClient db, ObjectMapper json) { this.db = db; this.json = json; }

    public void add(String actor, String action, String entity, Object entityId, Map<String, ?> detail) {
        db.sql("INSERT INTO audit_log (actor, action, entity, entity_id, detail) VALUES (?, ?, ?, ?, ?::jsonb)")
            .params(actor, action, entity, entityId.toString(), json.writeValueAsString(detail)).update();
    }

    public List<Entry> latest(int limit) {
        return db.sql("SELECT id, at::text AS at, actor, action, entity, entity_id, detail::text AS detail, hash FROM audit_log ORDER BY id DESC LIMIT ?")
            .param(limit).query(Entry.class).list();
    }

    /** Null when every entry still adds up. */
    public Long firstBroken() {
        return db.sql("SELECT coalesce(audit_first_broken(), 0)").query(Long.class).optional().filter(n -> n != 0).orElse(null);
    }
}
