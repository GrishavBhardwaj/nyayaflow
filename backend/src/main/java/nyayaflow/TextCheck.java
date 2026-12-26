package nyayaflow;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Plain-code checks that what the AI quoted is really on the page, and that its tidy value agrees with the quote. */
final class TextCheck {
    private TextCheck() {}

    /** Lower case letters, marks and digits only; Hindi digits become 0-9. */
    static String squash(String s) {
        StringBuilder b = new StringBuilder();
        Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase().codePoints().forEach(c -> {
            if (Character.isDigit(c)) b.append(Character.digit(c, 10));
            else if (Character.isLetter(c) || Character.getType(c) == Character.NON_SPACING_MARK || Character.getType(c) == Character.COMBINING_SPACING_MARK) b.appendCodePoint(c);
        });
        return b.toString();
    }

    static String quote(String verbatim, String ocrText) {
        String q = squash(verbatim), t = squash(ocrText);
        if (q.isEmpty() || t.isEmpty()) return "MISMATCH";
        if (t.contains(q)) return "MATCH";
        return bestSimilarity(q, t) >= 0.8 ? "PARTIAL" : "MISMATCH";
    }

    /** 1 - (edits needed to find q somewhere inside t) / length of q. */
    static double bestSimilarity(String q, String t) {
        int[] prev = new int[t.length() + 1];
        for (int i = 1; i <= q.length(); i++) {
            int[] cur = new int[t.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= t.length(); j++)
                cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, prev[j - 1] + (q.charAt(i - 1) == t.charAt(j - 1) ? 0 : 1));
            prev = cur;
        }
        int best = Integer.MAX_VALUE;
        for (int v : prev) best = Math.min(best, v);
        return 1 - (double) best / q.length();
    }

    /** True when the value has the right form for its type. */
    static boolean wellFormed(String type, String value) {
        try {
            return switch (type) {
                case "DATE" -> value.matches("\\d{4}-\\d{2}-\\d{2}") && LocalDate.parse(value) != null;
                case "AMOUNT" -> value.matches("\\d{1,13}(\\.\\d{1,2})?");
                case "INTEGER" -> value.matches("\\d{1,9}");
                default -> !value.isBlank() && value.length() <= 2000;
            };
        } catch (java.time.DateTimeException e) { return false; }
    }

    /** Does the tidy value agree with the digits in the quote? */
    static String value(String type, String value, String verbatim) {
        List<String> numbers = numbers(verbatim);
        return switch (type) {
            case "DATE" -> {
                LocalDate d = LocalDate.parse(value);
                if (numbers.size() < 2) yield "NOT_CHECKED";
                boolean day = numbers.stream().anyMatch(n -> strip(n).equals("" + d.getDayOfMonth()));
                boolean year = numbers.stream().anyMatch(n -> n.equals("" + d.getYear()) || n.equals("%02d".formatted(d.getYear() % 100)));
                boolean month = numbers.size() < 3 || numbers.stream().anyMatch(n -> strip(n).equals("" + d.getMonthValue()));
                // 05/06 read as 6 May: both numbers are there, but in the wrong order for a day-first country.
                boolean dayFirst = numbers.size() != 3 || numbers.getFirst().length() > 2 || strip(numbers.getFirst()).equals("" + d.getDayOfMonth());
                yield day && month && year && dayFirst ? "MATCH" : "MISMATCH";
            }
            case "AMOUNT", "INTEGER" -> {
                if (numbers.isEmpty()) yield "NOT_CHECKED";
                String want = strip(value.replaceAll("\\.0{1,2}$", ""));
                String joined = verbatim.replaceAll("(?<=\\p{Nd}),\\s?(?=\\p{Nd})", "");
                yield numbers(joined).stream().anyMatch(n -> strip(n).equals(want.replaceAll("\\..*", ""))) ? "MATCH" : "MISMATCH";
            }
            default -> "NOT_CHECKED";
        };
    }

    private static List<String> numbers(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int c : (s + " ").codePoints().toArray()) {
            if (Character.isDigit(c)) cur.append(Character.digit(c, 10));
            else if (!cur.isEmpty()) { out.add(cur.toString()); cur.setLength(0); }
        }
        return out;
    }

    private static String strip(String n) { return n.replaceFirst("^0+(?=.)", ""); }

    /** The box around the quoted words, or around the whole lines when the words can't be picked out. */
    static double[] box(List<Ocr.Word> words, String verbatim) {
        String q = squash(verbatim == null ? "" : verbatim);
        int bestFrom = 0, bestTo = words.size(), bestLen = 0;
        for (int from = 0; from < words.size() && !q.isEmpty(); from++) {
            StringBuilder run = new StringBuilder();
            for (int to = from; to < words.size(); to++) {
                String w = squash(words.get(to).t());
                if (from == to && w.isEmpty()) break;
                run.append(w);
                if (!q.contains(run)) break;
                if (run.length() > bestLen) { bestLen = run.length(); bestFrom = from; bestTo = to + 1; }
            }
        }
        if (bestLen * 2 < q.length()) { bestFrom = 0; bestTo = words.size(); }
        double[] b = {1, 1, 0, 0};
        for (var w : words.subList(bestFrom, bestTo)) {
            b[0] = Math.min(b[0], w.b()[0]); b[1] = Math.min(b[1], w.b()[1]);
            b[2] = Math.max(b[2], w.b()[2]); b[3] = Math.max(b[3], w.b()[3]);
        }
        return b;
    }
}
