package nyayaflow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The citation gate, steps 1 and 2: does the source exist, and are the quoted words really in it?
 * It never says a citation supports a point. That is step 3, by a separate check and then a person.
 */
@Component
class Citations {
    enum Status { FOUND, NEEDS_PLACE, NO_SUCH_PLACE, NAME_MISMATCH, NOT_IN_LIBRARY, QUOTE_FOUND, QUOTE_NOT_FOUND;
        boolean blocked() { return this != FOUND && this != QUOTE_FOUND; } }
    record Item(String text, Status status, boolean blocked, String message, UUID passageId, String source, String place) {}
    record Report(List<Item> citations, List<Item> quotes, boolean blocked) {}
    record Source(UUID id, String key, String kind, String title, String citation, List<String> aliases, java.time.LocalDate inForceTo) {}
    record Place(UUID id, UUID sourceId, String locator) {}
    private record SourceRow(UUID id, String key, String kind, String title, String citation, String aliases, java.time.LocalDate inForceTo) {}

    private static final String NAME = "[A-Z][\\w.&'’-]*(?:\\s+(?:[A-Z][\\w.&'’-]*|and|of|the|&))*";
    private static final Pattern
        CASE_NAME = Pattern.compile("(" + NAME + ")\\s+(?:v\\.?|vs\\.?|versus)\\s+(" + NAME + ")"),
        CASE_NUMBER = Pattern.compile("\\b(?:19|20)\\d{2}\\s?INSC\\s?\\d+\\b|\\(\\d{4}\\)\\s?(?:Supp\\s?)?\\d+\\s?SCC(?:\\s?\\([A-Za-z]+\\))?\\s?\\d+|\\bAIR\\s?\\(?\\d{4}\\)?\\s?[A-Z][A-Za-z]*\\s?\\d+|\\[\\d{4}\\]\\s?\\d+\\s?S\\.?\\s?C\\.?\\s?R\\.?\\s?\\d+|\\b\\d{4}\\s?SCC\\s?On\\s?Line\\s?[A-Z][A-Za-z]*\\s?\\d+|\\b\\d{4}\\s?SCC\\s?\\([A-Za-z]+\\)\\s?\\d+|\\b\\d{4}:[A-Z]{2,}:\\d+(?:-[A-Z]+)?|\\b(?:Suo\\s+Motu\\s+)?(?:Writ|Transfer|Special\\s+Leave)\\s+Petition\\s?(?:\\([A-Za-z.]+\\))?\\s?Nos?\\.?\\s?[\\d–-]+\\s?(?:of|/)\\s?\\d{4}|\\b(?:Criminal|Civil|Crl\\.?)\\s?(?:Appeal|A\\.)\\s?Nos?\\.?\\s?[\\d–-]+\\s?(?:of|/)\\s?\\d{4}"),
        SECTION = Pattern.compile("(?i:\\bsections?|\\bsecs?\\.|\\bss?\\.|\\bu/s\\.?|§|धारा)\\s*(\\d{1,3}\\s?[A-Z]{0,2}\\b(?:\\s?\\([0-9A-Za-z]{1,4}\\))*(?:\\s?(?:,|and|&|to|or|read with|r/w|/)\\s?(?:section\\s?)?\\d{1,3}[A-Z]{0,2}\\b(?:\\s?\\([0-9A-Za-z]{1,4}\\))*)*)"),
        NUMBER = Pattern.compile("(\\d{1,3})\\s?([A-Z]{0,2})\\b((?:\\s?\\([0-9A-Za-z]{1,4}\\))*)"),
        ACT = Pattern.compile("^[,\\s]*(?:of\\s+)?(?:the\\s+)?((?:[A-Z][\\w.&'’-]*\\s+(?:of\\s+)?){0,5}?(?:Act|Code|Sanhita|Adhiniyam|Rules|Constitution)\\b|(?:Cr\\.?\\s?P\\.?\\s?C|I\\.?P\\.?C|C\\.?P\\.?C|N\\.?\\s?I\\.?\\s?Act|B\\.?N\\.?S\\.?S|B\\.?N\\.?S|B\\.?S\\.?A|I\\.?E\\.?A|G\\.?C\\.?A)\\b)\\.?"),
        PARA = Pattern.compile("(?i)\\bpara(?:graph)?s?\\.?\\s?(\\d{1,3}(?:\\.\\d{1,2})?)"),
        PLACE = Pattern.compile("(?i)^[,\\s]*((?:para(?:graph)?s?\\.?\\s?\\d{1,3}(?:\\.\\d{1,2})?|opening)(?:, page \\d{1,3}| \\(opinion \\d\\)))"),
        QUOTE = Pattern.compile("“([^”]{15,})”|\"([^\"]{15,})\"");
    private static final Set<String> NOISE = Set.of("ltd", "limited", "pvt", "private", "the", "and", "of", "ors", "others", "another", "anr", "state", "union", "india", "sri", "shri", "smt", "dr", "company", "co", "in", "see", "also", "since", "deceased", "through", "ms", "promoters");
    private static final Set<String> COMMON = Set.of("singh", "kumar", "patel", "shah", "sharma", "gupta", "rao", "khan", "jain", "das", "verma", "reddy", "devi", "bar", "bank", "association", "enterprises", "industries", "pradesh", "uttar", "punjab");

    private final JdbcClient db;
    private volatile List<Source> sources;
    private volatile Map<UUID, List<Place>> places;

    Citations(JdbcClient db) { this.db = db; }

    /** The library only changes when a migration runs, so it is read once. */
    private void load() {
        if (sources != null) return;
        places = db.sql("SELECT p.id, p.source_id, p.locator FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key IS NOT NULL ORDER BY p.sort_no").query(Place.class).list().stream().collect(Collectors.groupingBy(Place::sourceId));
        sources = db.sql("SELECT id, key, kind, title, citation, array_to_string(aliases, '|') AS aliases, in_force_to FROM legal_source WHERE key IS NOT NULL").query(SourceRow.class).list().stream()
            .map(r -> new Source(r.id(), r.key(), r.kind(), r.title(), r.citation(), Arrays.stream(r.aliases().split("\\|")).filter(a -> !a.isBlank()).toList(), r.inForceTo())).toList();
    }

    // ---- what the agents will use: a passage and the words taken from it ----

    /** The database holds the only copy of this rule, and applies it again when a citation is stored. */
    Item quote(UUID passage, String words) {
        record Row(String title, String locator, boolean ok) {}
        Optional<Row> row = db.sql("SELECT s.title, p.locator, quote_in(?, p.text, 12) AS ok FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE p.id = ?").params(words, passage).query(Row.class).optional();
        if (row.isEmpty()) return item(words, Status.NOT_IN_LIBRARY, "This passage does not exist.", null, null, null);
        return row.get().ok() ? item(words, Status.QUOTE_FOUND, "These words are in the passage.", passage, row.get().title(), row.get().locator())
            : item(words, Status.QUOTE_NOT_FOUND, "These words are not in " + row.get().title() + ", " + row.get().locator() + ".", passage, row.get().title(), row.get().locator());
    }

    // ---- free text: find every citation and quotation, and check each one ----

    Report check(String text) {
        load();
        List<Item> found = new ArrayList<>();
        List<int[]> used = new ArrayList<>();
        Set<UUID> cited = new HashSet<>();      // passages, or whole judgments when no paragraph is given
        List<UUID> whole = new ArrayList<>();
        // Judgments: a name, a number, or a name followed closely by its number.
        List<Object[]> cases = new ArrayList<>(); // start, end, name or null, number or null
        for (Matcher m = CASE_NAME.matcher(text); m.find(); ) cases.add(new Object[] {m.start(), m.end(), m.toMatchResult(), new ArrayList<String>()});
        for (Matcher m = CASE_NUMBER.matcher(text); m.find(); ) {
            int at = m.start();
            Object[] near = cases.stream().filter(c -> c[2] != null && at >= (int) c[1] - 1 && at - (int) c[1] <= 45 && !text.substring((int) c[1], at).matches("(?s).*[.;]\\s+[A-Z][a-z].*")).reduce((_, b) -> b).orElse(null);
            if (near != null) { @SuppressWarnings("unchecked") var list = (List<String>) near[3]; list.add(m.group()); near[1] = m.end(); }
            else cases.add(new Object[] {m.start(), m.end(), null, new ArrayList<>(List.of(m.group()))});
        }
        cases.sort((a, b) -> (int) a[0] - (int) b[0]);
        for (int i = 0; i < cases.size(); i++) {
            Object[] c = cases.get(i);
            int start = (int) c[0], end = (int) c[1], limit = Math.min(text.length(), i + 1 < cases.size() ? (int) cases.get(i + 1)[0] : text.length());
            @SuppressWarnings("unchecked") var numbers = (List<String>) c[3];
            Matcher after = PARA.matcher(text.substring(end, Math.min(limit, end + 40))), before = Pattern.compile("(?i)para(?:graph)?s?\\.?\\s?(\\d{1,3}(?:\\.\\d{1,2})?)\\s+(?:of|in)\\s+(?:the\\s+)?$").matcher(text.substring(Math.max(0, start - 30), start));
            String para = after.find() ? after.group(1) : before.find() ? before.group(1) : null;
            // Some paragraphs run over pages or are in a second opinion, and are listed as "Para 17, page 16" or "Para 8 (opinion 2)".
            Matcher place = PLACE.matcher(text.substring(end, Math.min(limit, end + 40)));
            if (place.find()) para = place.group(1);
            found.add(judgment(text.substring(start, end).trim(), (java.util.regex.MatchResult) c[2], numbers, para, cited, whole));
            used.add(new int[] {start, end});
        }
        // Sections of Acts.
        Source act = null;
        for (Matcher m = SECTION.matcher(text); m.find(); ) {
            Matcher named = ACT.matcher(text.substring(m.end(), Math.min(text.length(), m.end() + 90)));
            String name = named.find() ? named.group(1).trim() : null;
            boolean known = true;
            if (name != null && !name.matches("(?i)(said |same |this )?(act|code|sanhita|adhiniyam)")) { act = act(name).orElse(null); known = act != null; }
            else if (act == null) act = source("ni");
            for (Matcher n = NUMBER.matcher(m.group(1)); n.find(); ) {
                String label = "Section " + n.group(1) + n.group(2) + n.group(3).replace(" ", "") + (name == null ? "" : ", " + name);
                found.add(known ? section(label, act, n.group(1) + n.group(2), n.group(3), name == null, cited) : item(label, Status.NOT_IN_LIBRARY, name + " is not in the library, so this cannot be checked.", null, null, null));
            }
            if (!known) act = null;
        }
        List<Item> quotes = new ArrayList<>();
        for (Matcher m = QUOTE.matcher(text); m.find(); ) {
            String words = m.group(1) != null ? m.group(1) : m.group(2);
            if (words.trim().split("\\s+").length >= 5) quotes.add(quoted(words, cited, whole));
        }
        return new Report(found, quotes, found.stream().anyMatch(Item::blocked) || quotes.stream().anyMatch(Item::blocked));
    }

    private Item judgment(String label, java.util.regex.MatchResult name, List<String> numbers, String para, Set<UUID> cited, List<UUID> whole) {
        List<Source> byName = name == null ? List.of() : sources.stream().filter(s -> s.kind().equals("JUDGMENT") && named(s, name.group(1), name.group(2))).toList();
        Source hit = null;
        for (String number : numbers) {
            Source s = byNumber(number).orElse(null);
            if (s == null) return item(label, Status.NOT_IN_LIBRARY, byName.isEmpty() ? number + " is not in the library." + mention(number) : "The case is in the library as " + byName.getFirst().citation() + ", but " + number + " is not one of its recorded citations.", null, null, null);
            if (hit != null && hit != s) return item(label, Status.NAME_MISMATCH, "These citations belong to different judgments.", null, null, null);
            hit = s;
        }
        if (hit != null && name != null && !byName.contains(hit)) return item(label, Status.NAME_MISMATCH, String.join(", ", numbers) + " is " + hit.title() + ", not this case.", null, hit.title(), null);
        if (hit == null && byName.size() > 1) return item(label, Status.NEEDS_PLACE, "More than one judgment fits this name. Give its citation.", null, null, null);
        if (hit == null && byName.size() == 1) hit = byName.getFirst();
        if (hit == null) return item(label, Status.NOT_IN_LIBRARY, "This judgment is not in the library." + mention(label), null, null, null);
        UUID id = hit.id();
        var here = places.get(id);
        if (para != null && (para.contains(", page ") || para.contains(" (opinion "))) {
            String asked = para.replaceFirst("(?i)^para(?:graph)?s?\\.?\\s?", "Para ");
            var one = here.stream().filter(p -> p.locator().equalsIgnoreCase(asked)).findFirst();
            if (one.isPresent()) {
                cited.add(one.get().id());
                return item(label + ", " + one.get().locator(), Status.FOUND, "Found in " + hit.title() + ".", one.get().id(), hit.title(), one.get().locator());
            }
            para = asked.startsWith("Para ") ? asked.substring(5).split("[, ]")[0] : null;
        }
        if (para == null) {
            if (here.stream().noneMatch(p -> p.locator().startsWith("Para"))) { whole.add(id); return item(label, Status.NEEDS_PLACE, "In the library. It has no paragraph numbers, so choose the page from the library.", here.getFirst().id(), hit.title(), null); }
            whole.add(id);
            return item(label, Status.NEEDS_PLACE, "In the library as " + hit.citation() + ". Give the paragraph relied on.", here.getFirst().id(), hit.title(), null);
        }
        String number = para;
        var places = here.stream().filter(p -> p.locator().equals("Para " + number) || p.locator().startsWith("Para " + number + ", ") || p.locator().startsWith("Para " + number + " (")).toList();
        if (places.isEmpty()) return item(label + ", para " + para, Status.NO_SUCH_PLACE, "The judgment is in the library, but it has no separate paragraph " + para + ". The last is " + here.getLast().locator().replaceFirst("Para", "paragraph") + ".", here.getFirst().id(), hit.title(), null);
        places.forEach(p -> cited.add(p.id()));
        return item(label + ", para " + para, Status.FOUND, "Found in " + hit.title() + ".", places.getFirst().id(), hit.title(), places.getFirst().locator());
    }

    private Item section(String label, Source act, String number, String parts, boolean assumed, Set<UUID> cited) {
        Optional<Place> place = places.get(act.id()).stream().filter(p -> p.locator().equals("Section " + number.replace(" ", ""))).findFirst();
        String read = assumed ? " Read as the " + act.title() + ", because no other Act is named here." : "";
        if (place.isEmpty()) return item(label, Status.NO_SUCH_PLACE, "The " + act.title() + " has no section " + number + " in the library." + read, null, act.title(), null);
        if (!parts.isBlank()) {
            String body = db.sql("SELECT text FROM source_passage WHERE id = ?").param(place.get().id()).query(String.class).single();
            for (Matcher m = Pattern.compile("\\([0-9A-Za-z]{1,4}\\)").matcher(parts); m.find(); )
                if (!body.contains(m.group())) return item(label, Status.NO_SUCH_PLACE, "Section " + number + " exists, but it has no part " + m.group() + "." + read, place.get().id(), act.title(), place.get().locator());
        }
        cited.add(place.get().id());
        return item(label, Status.FOUND, "Found in the " + act.title() + "." + read + (act.inForceTo() == null ? "" : " Repealed from 1 July 2024, but it still governs older cases."), place.get().id(), act.title(), place.get().locator());
    }

    private Item quoted(String words, Set<UUID> cited, List<UUID> whole) {
        if (cited.isEmpty() && whole.isEmpty()) return item(words, Status.QUOTE_NOT_FOUND, "No source in the library is cited for these words.", null, null, null);
        for (UUID p : cited) { Item i = quote(p, words); if (i.status() == Status.QUOTE_FOUND) return item(words, Status.QUOTE_FOUND, "Found in " + i.source() + ", " + i.place() + ".", p, i.source(), i.place()); }
        record Row(UUID id, String title, String locator) {}
        String pick = "SELECT p.id, s.title, p.locator FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.key IS NOT NULL AND quote_in(?, p.text, 12) ";
        if (!whole.isEmpty()) {
            var in = db.sql(pick + "AND s.id = ANY(string_to_array(?, ',')::uuid[]) ORDER BY p.sort_no LIMIT 1").params(words, whole.stream().map(UUID::toString).collect(Collectors.joining(","))).query(Row.class).optional();
            if (in.isPresent()) return item(words, Status.QUOTE_FOUND, "Found in " + in.get().title() + ", " + in.get().locator() + ".", in.get().id(), in.get().title(), in.get().locator());
        }
        var other = db.sql(pick + "ORDER BY s.kind DESC, p.sort_no LIMIT 1").param(words).query(Row.class).optional();
        return item(words, Status.QUOTE_NOT_FOUND, "These words are not in the source cited." + other.map(o -> " They are in " + o.title() + ", " + o.locator() + ".").orElse(" They are not anywhere in the library."), other.map(Row::id).orElse(null), null, null);
    }

    // ---- finding sources ----

    private static Item item(String text, Status s, String message, UUID passage, String source, String place) { return new Item(text, s, s.blocked(), message, passage, source, place); }
    private Source source(String key) { return sources.stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow(); }

    private Optional<Source> act(String name) {
        String n = squash(name);
        return sources.stream().filter(s -> s.kind().equals("STATUTE") && (squash(s.title()).startsWith(n) && n.length() > 8 || s.aliases().stream().anyMatch(a -> squash(a).equals(n)))).findFirst();
    }

    private Optional<Source> byNumber(String number) {
        String n = squash(number);
        // "Criminal Appeal Nos. 1870-1909 of 2012" must match as a whole, so a longer number never passes for a shorter one.
        return sources.stream().filter(s -> s.kind().equals("JUDGMENT") && (Arrays.stream(s.citation().split(", (?=\\[)")).anyMatch(c -> same(c, n)) || s.aliases().stream().anyMatch(a -> same(a, n)))).findFirst();
    }
    private static boolean same(String a, String squashed) { return squash(a).replace("nos", "no").equals(squashed.replace("nos", "no").replaceFirst("^crl", "criminal")); }

    private static boolean named(Source s, String left, String right) {
        String[] sides = s.title().split(" v\\. ");
        if (sides.length != 2) return false;
        Set<String> l = words(left), r = words(right), a = words(sides[0]), b = words(sides[1]);
        boolean leftFits = !l.isEmpty() && (tail(left, a) || l.containsAll(a) && !a.isEmpty() || a.containsAll(l)), rightFits = r.isEmpty() ? b.isEmpty() : b.containsAll(r) || r.containsAll(b) && !b.isEmpty();
        Set<String> telling = new HashSet<>(l); telling.addAll(r); telling.removeAll(COMMON);
        return leftFits && rightFits && !telling.isEmpty();
    }
    /** A sentence can run into a name ("The Court in Rangappa"), so the last words of the left side are enough. */
    private static boolean tail(String left, Set<String> title) {
        String[] w = left.trim().split("\\s+");
        for (int from = 0; from < w.length; from++) { Set<String> t = words(String.join(" ", Arrays.copyOfRange(w, from, w.length))); if (!t.isEmpty() && title.equals(t)) return true; }
        return false;
    }
    private static Set<String> words(String s) { return Arrays.stream(s.toLowerCase(Locale.ENGLISH).replace(".", " ").replaceAll("[^a-z\\s-]", "").split("[\\s-]+")).filter(w -> w.length() > 2 && !NOISE.contains(w)).collect(Collectors.toSet()); }
    static String squash(String s) { return TextCheck.squash(s); }

    /** Where a judgment that is not in the library is talked about by one that is. */
    private String mention(String what) {
        if (squash(what).length() < 8) return "";
        record Row(String title, String locator) {}
        return db.sql("SELECT s.title, p.locator FROM source_passage p JOIN legal_source s ON s.id = p.source_id WHERE s.kind = 'JUDGMENT' AND s.key IS NOT NULL AND strpos(law_squash(p.text), law_squash(?)) > 0 ORDER BY s.in_force_from DESC, p.sort_no LIMIT 1")
            .param(what).query(Row.class).optional().map(r -> " It is mentioned in " + r.title() + ", " + r.locator() + ", but the judgment itself has not been read.").orElse("");
    }
}
