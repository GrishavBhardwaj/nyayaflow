package nyayaflow;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Plain-code checks on the words of one claim: dates and sums nobody gave, and remarks about a person's character. No AI. */
final class ClaimCheck {
    private ClaimCheck() {}

    private static final String MONTHS = "january|february|march|april|may|june|july|august|september|october|november|december";
    private static final Pattern
        DAY_FIRST = Pattern.compile("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?(" + MONTHS + ")\\s*,?\\s*(\\d{4})"),
        MONTH_FIRST = Pattern.compile("(?i)\\b(" + MONTHS + ")\\s+(\\d{1,2})(?:st|nd|rd|th)?\\s*,?\\s*(\\d{4})"),
        NUMERIC = Pattern.compile("\\b(\\d{1,2})[./-](\\d{1,2})[./-](\\d{4})\\b"), ISO = Pattern.compile("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b"),
        MONEY = Pattern.compile("(?i)(?:₹|\\brs\\.?|\\binr)\\s?(\\d[\\d,]*(?:\\.\\d+)?)"), NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?"),
        PERSON = Pattern.compile("(?i)\\b(?:(?:complainant|accused|drawer|payee|witness|director|deponent|he|she|they)\\b[^.]{0,60}\\b(?:is|was|are|were|seems?|appears?|has|have)\\b[^.]{0,30}\\b(?:dishonest|untrustworthy|not trustworthy|unreliable (?:person|witness)|a liar|lying|of (?:bad|poor|doubtful) character|not (?:a )?credible|habitual|likely to (?:default|offend|reoffend|repeat|abscond))|credibility (?:score|rating)|risk (?:score|rating)|habitual (?:defaulter|offender|litigant))");

    /** Words that decide this case. Only the judge does that. "If the accused is convicted" is a condition, not a decision. */
    private static final Pattern DECIDES = Pattern.compile("(?i)\\b(?:this court (?:hereby )?(?:finds|holds|concludes|convicts|acquits)|it is hereby (?:held|ordered)|we (?:find|hold|conclude) that)\\b|(?<!\\b(?:if|once|when|where|unless|that|whether) )\\bthe accused (?:is|stands) (?:hereby |not )?(?:guilty|convicted|acquitted)\\b");

    record Known(Set<LocalDate> dates, Set<BigDecimal> numbers) {}

    static Known known(Iterable<String> texts) {
        Known k = new Known(new HashSet<>(), new HashSet<>());
        for (String t : texts) if (t != null) { String s = digits(t); k.dates().addAll(dates(s)); for (Matcher m = NUMBER.matcher(s); m.find(); ) k.numbers().add(number(m.group())); }
        return k;
    }

    /** What is wrong with the wording, in plain sentences. Empty when nothing was found. */
    static List<String> problems(String claim, Known known) {
        List<String> out = new ArrayList<>();
        String s = digits(claim);
        for (LocalDate d : dates(s)) if (!known.dates().contains(d)) out.add("The date " + Checklist.date(d) + " is not in the record or the law given.");
        for (Matcher m = MONEY.matcher(s); m.find(); ) if (!known.numbers().contains(number(m.group(1)))) out.add("The amount " + m.group().trim() + " is not in the record or the law given.");
        if (DECIDES.matcher(claim).find()) out.add("This reads like the court's own decision. Only the judge decides.");
        if (PERSON.matcher(claim).find()) out.add("This comments on a person's honesty, character or future conduct, which is not allowed.");
        return out.stream().distinct().toList();
    }

    static boolean aboutAPerson(String text) { return PERSON.matcher(text).find(); }

    private static Set<LocalDate> dates(String s) {
        Set<LocalDate> found = new HashSet<>();
        for (Matcher m = DAY_FIRST.matcher(s); m.find(); ) add(found, m.group(3), month(m.group(2)), m.group(1));
        for (Matcher m = MONTH_FIRST.matcher(s); m.find(); ) add(found, m.group(3), month(m.group(1)), m.group(2));
        for (Matcher m = NUMERIC.matcher(s); m.find(); ) add(found, m.group(3), Integer.parseInt(m.group(2)), m.group(1));
        for (Matcher m = ISO.matcher(s); m.find(); ) add(found, m.group(1), Integer.parseInt(m.group(2)), m.group(3));
        return found;
    }
    private static void add(Set<LocalDate> to, String y, int m, String d) { try { to.add(LocalDate.of(Integer.parseInt(y), m, Integer.parseInt(d))); } catch (DateTimeException e) { /* not a date */ } }
    private static int month(String name) { return List.of(MONTHS.split("\\|")).indexOf(name.toLowerCase(Locale.ENGLISH)) + 1; }
    private static BigDecimal number(String n) { return new BigDecimal(n.replace(",", "")).stripTrailingZeros(); }
    private static String digits(String s) { StringBuilder b = new StringBuilder(); s.codePoints().forEach(c -> { if (Character.isDigit(c)) b.append(Character.digit(c, 10)); else b.appendCodePoint(c); }); return b.toString(); }
}
