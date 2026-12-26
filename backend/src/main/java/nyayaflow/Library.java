package nyayaflow;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Acts and judgments shipped with the app, made by legal_data/build.sh. Search vectors are worked out once, ahead of time. */
final class Library {
    static final String TEXT = "/law/library-2026-12.jsonl.gz", VECTORS = "/law/vectors-2026-12.bin";
    static final int SIZE = 384;
    private Library() {}

    static List<JsonNode> sources() throws IOException {
        var json = JsonMapper.builder().build();
        List<JsonNode> list = new ArrayList<>();
        try (var in = new BufferedReader(new InputStreamReader(new GZIPInputStream(open(TEXT)), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) if (!line.isBlank()) list.add(json.readTree(line));
        }
        return list;
    }
    static InputStream open(String name) throws IOException {
        InputStream in = Library.class.getResourceAsStream(name);
        if (in == null) throw new IOException(name + " is missing. Run legal_data/build.sh.");
        return in;
    }

    /** What the language model reads for one piece: where it comes from, then the words. */
    static String context(JsonNode source, JsonNode passage, String chunk) {
        String heading = passage.path("heading").isNull() ? "" : ", " + passage.path("heading").asString();
        return source.get("title").asString() + ", " + passage.get("locator").asString() + heading + ". " + chunk;
    }

    /** Vectors are stored as one signed byte per number, which is close enough for ranking and keeps the file small. */
    static byte[] pack(float[] v) { byte[] b = new byte[v.length]; for (int i = 0; i < v.length; i++) b[i] = (byte) Math.clamp(Math.round(v[i] * 512), -127, 127); return b; }
    static String literal(byte[] all, int at) { StringBuilder s = new StringBuilder("["); for (int i = 0; i < SIZE; i++) s.append(i == 0 ? "" : ",").append(all[at * SIZE + i]); return s.append(']').toString(); }

    /** Makes the vector file. Run by legal_data/build.sh: model folder, then output file. */
    static void main(String[] args) throws Exception {
        List<String> texts = new ArrayList<>();
        for (JsonNode s : sources()) for (JsonNode p : s.get("passages")) { for (JsonNode c : p.get("chunks")) texts.add(context(s, p, c.asString())); for (JsonNode c : p.path("hindi")) texts.add(c.asString()); }
        byte[] out = new byte[texts.size() * SIZE];
        int threads = Math.max(1, Math.min(12, Runtime.getRuntime().availableProcessors() - 4));
        try (var model = new Embedder(Path.of(args[0]), 1); var pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < texts.size(); i++) { int n = i; jobs.add(pool.submit(() -> { System.arraycopy(pack(model.passage(texts.get(n))), 0, out, n * SIZE, SIZE); return null; })); }
            for (var j : jobs) j.get();
        }
        Files.write(Path.of(args[1]), out);
        System.out.println(texts.size() + " pieces, " + out.length + " bytes");
    }

    /** Loads the library as the database owner. The app's own account cannot add or change law. */
    @Component
    static final class V7__law_library extends BaseJavaMigration {
        @Override public Integer getChecksum() {
            try (var a = open(TEXT); var b = open(VECTORS)) { CRC32 c = new CRC32(); c.update(a.readAllBytes()); c.update(b.readAllBytes()); return (int) c.getValue(); }
            catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        }
        @Override public void migrate(Context context) throws Exception {
            byte[] vectors;
            try (var in = open(VECTORS)) { vectors = in.readAllBytes(); }
            int n = 0;
            var db = context.getConnection();
            try (var source = db.prepareStatement("INSERT INTO legal_source (id, key, kind, title, citation, url, retrieved_on, sha256, sha256_of, aliases, in_force_from, in_force_to) VALUES (?,?,?,?,?,?,'2026-12-23',?,'FILE',?,?::date,?::date)");
                 var passage = db.prepareStatement("INSERT INTO source_passage (id, source_id, locator, heading, text, page, sort_no) VALUES (?,?,?,?,?,?,?)");
                 var chunk = db.prepareStatement("INSERT INTO passage_chunk (passage_id, chunk_no, text, embedding, words) VALUES (?,?,?,?::vector,setweight(to_tsvector('english', ?), 'A') || to_tsvector('english', ?))")) {
                for (JsonNode s : sources()) {
                    var id = java.util.UUID.randomUUID();
                    List<String> aliases = new ArrayList<>();
                    s.get("aliases").forEach(a -> aliases.add(a.asString()));
                    Object[] v = {id, s.get("key").asString(), s.get("kind").asString(), s.get("title").asString(), s.get("citation").asString(), s.get("url").asString(), s.get("sha256").asString(), db.createArrayOf("text", aliases.toArray()), s.get("from").asString(), s.get("to").isNull() ? null : s.get("to").asString()};
                    for (int i = 0; i < v.length; i++) source.setObject(i + 1, v[i]);
                    source.executeUpdate();
                    int sort = 0;
                    for (JsonNode p : s.get("passages")) {
                        var pid = java.util.UUID.randomUUID();
                        String heading = p.get("heading").isNull() ? null : p.get("heading").asString();
                        Object[] w = {pid, id, p.get("locator").asString(), heading, p.get("text").asString(), p.get("page").asInt(), ++sort};
                        for (int i = 0; i < w.length; i++) passage.setObject(i + 1, w[i]);
                        passage.addBatch();
                        int c = 0;
                        for (JsonNode t : p.get("chunks")) {
                            Object[] x = {pid, ++c, t.asString(), literal(vectors, n++), s.get("title").asString() + " " + p.get("locator").asString() + " " + (heading == null ? "" : heading), t.asString()};
                            for (int i = 0; i < x.length; i++) chunk.setObject(i + 1, x[i]);
                            chunk.addBatch();
                        }
                        c = 100; // Hindi pieces come after the English ones and only help to find the section
                        for (JsonNode t : p.path("hindi")) {
                            Object[] x = {pid, ++c, t.asString(), literal(vectors, n++), "", t.asString()};
                            for (int i = 0; i < x.length; i++) chunk.setObject(i + 1, x[i]);
                            chunk.addBatch();
                        }
                    }
                    passage.executeBatch();
                    chunk.executeBatch();
                }
            }
            try (var s = db.createStatement()) { s.execute("SELECT index_library_words()"); s.execute("ANALYZE passage_chunk, chunk_word"); }
            if (n * SIZE != vectors.length) throw new IllegalStateException("The library text and its vectors do not belong together. Run legal_data/build.sh.");
        }
    }
}
