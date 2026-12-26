package nyayaflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The one shared copy of what agents are asked and how they must answer. */
@Component
public class Prompts {
    public record Field(String key, String label, String type, boolean perCheque) {}
    public record DocType(String key, String label, List<Field> fields) {}

    private final Map<String, DocType> types = new LinkedHashMap<>();
    final String instructions, schema, fingerprint, content;

    Prompts(App.Settings settings, ObjectMapper json) throws IOException {
        Path dir = settings.promptsDir().resolve("extract");
        instructions = Files.readString(dir.resolve("instructions.md"));
        schema = Files.readString(dir.resolve("schema.json"));
        String fields = Files.readString(dir.resolve("fields.json"));
        content = instructions + "\n---\n" + schema + "\n---\n" + fields;
        fingerprint = FileVault.sha256(content.getBytes());
        for (var e : json.readTree(fields).properties()) {
            List<Field> list = new ArrayList<>();
            for (JsonNode f : e.getValue().get("fields")) list.add(new Field(f.get(0).asString(), f.get(1).asString(), f.get(2).asString(), f.size() > 3));
            types.put(e.getKey(), new DocType(e.getKey(), e.getValue().get("label").asString(), list));
        }
    }

    public Map<String, DocType> types() { return types; }
}
