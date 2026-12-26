package nyayaflow;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;

/**
 * The Section 138 checklist. No AI and no database: confirmed facts, rules and a court calendar in; outcomes with every
 * counting step out. Where the law or the papers can be read two ways, both are worked out. If they disagree the outcome
 * is UNCLEAR. A missing date is never assumed. It says nothing about whether anyone is truthful or guilty.
 */
final class Checklist {
    enum Outcome { PASS, FAIL, UNCLEAR }
    record Fact(UUID id, UUID documentId, String docType, String key, int item, String value) {}
    record Rule(UUID id, String key, JsonNode value) {}
    record Step(String text, LocalDate date, UUID rule, UUID field) {}
    record Reading(String label, Outcome outcome, LocalDate lastDay, List<Step> steps) {}
    record Result(String key, String cheque, String title, Outcome outcome, String summary, List<Reading> readings) {}
    record Stage(String when, BigDecimal percent, BigDecimal extra, BigDecimal total) {}

    /** One value and the confirmed field it came from. */
    private record Val(String value, String where, UUID field) { LocalDate date() { return LocalDate.parse(value); } BigDecimal amount() { return new BigDecimal(value); } }
    /** One way of fixing the day the notice was received. */
    private record Service(String label, LocalDate day, Step step) {}

    /** One point about the law that governs this case, with how it was worked out. */
    record Item(String key, String title, String answer, List<Step> steps) {}

    /** Rules every check depends on. If one does not reach back to the filing date, the checks refuse to run. */
    static final List<String> NEEDS = List.of("presentation_months", "validity_months", "first_day", "month_corresponding", "month_day_before", "notice_days", "payment_days", "complaint_months", "month_from_cause", "early_complaint",
        "late_complaint", "unclaimed_date", "ordinary_post", "closed_last_day", "return_reasons", "other_reasons", "demand_amount", "part_payment", "company", "jurisdiction", "procedure_law", "evidence_law");

    static final Map<String, String> PAPERS = new LinkedHashMap<>();
    static { PAPERS.put("COMPLAINT", "complaint"); PAPERS.put("CHEQUE", "cheque"); PAPERS.put("RETURN_MEMO", "return memo"); PAPERS.put("DEMAND_NOTICE", "demand notice"); PAPERS.put("POSTAL_PROOF", "postal proof"); PAPERS.put("REPLY", "reply"); PAPERS.put("AFFIDAVIT", "affidavit"); PAPERS.put("OTHER_PAPER", "other paper"); }
    private static final Map<String, List<String>> PLACES = Map.of("DELHI", List.of("delhi", "दिल्ली"), "GURUGRAM", List.of("gurugram", "gurgaon", "गुरुग्राम", "गुड़गांव"));
    private static final Map<String, List<String>> REASONS = Map.of(
        "insufficient", List.of("insufficient", "अपर्याप्त"), "exceeds", List.of("exceeds arrangement", "exceeds the amount arranged"),
        "stopped", List.of("payment stopped", "stop payment", "stopped by drawer", "भुगतान रोक"), "closed", List.of("account closed", "खाता बंद"), "signature", List.of("signature", "हस्ताक्षर"));
    private static final DateTimeFormatter LONG = DateTimeFormatter.ofPattern("d MMMM uuuu (EEEE)", Locale.ENGLISH), SHORT = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    private final List<Fact> facts;
    private final int unconfirmedPapers;
    private final String court;
    private final Map<String, Rule> rules;
    private final CourtCalendar calendar;
    private final List<Result> out = new ArrayList<>();

    Checklist(List<Fact> facts, int unconfirmedPapers, String court, Map<String, Rule> rules, CourtCalendar calendar) {
        this.facts = facts; this.unconfirmedPapers = unconfirmedPapers; this.court = court; this.rules = rules; this.calendar = calendar;
    }

    /** The cheques in the complaint, or if it lists none, the cheques themselves. */
    List<String> cheques() {
        List<String> listed = facts.stream().filter(f -> f.docType().equals("COMPLAINT") && f.key().equals("cheque_number")).map(Fact::value).distinct().toList();
        return listed.isEmpty() ? facts.stream().filter(f -> f.docType().equals("CHEQUE") && f.key().equals("cheque_number")).map(Fact::value).distinct().toList() : listed;
    }

    List<Result> run() {
        out.clear();
        List<String> cheques = cheques();
        for (String c : cheques) { presented(c); returnReason(c); notice(c); }
        demand(cheques);
        serviceChecks();
        partPayment();
        company();
        jurisdiction();
        papersComplete(cheques);
        papersAgree(cheques);
        inOrder(cheques);
        return List.copyOf(out);
    }

    // ---- time limits ----

    private void presented(String cheque) {
        String title = "Cheque presented in time";
        var dates = of(cheque, "CHEQUE.cheque_date", "COMPLAINT.cheque_date");
        var presented = of(cheque, "RETURN_MEMO.presentation_date");
        if (missing("presented_in_time", cheque, title, dates, "date on the cheque", presented, "date the cheque was presented")) return;
        int months = rules.get("presentation_months").value().get("months").asInt(), validity = rules.get("validity_months").value().get("months").asInt();
        List<Reading> readings = new ArrayList<>();
        for (Val d : dates) for (Val p : presented) for (boolean corresponding : new boolean[] {true, false}) {
            LocalDate six = monthsAfter(d.date(), months, corresponding), three = monthsAfter(d.date(), validity, corresponding), last = three.isBefore(six) ? three : six;
            List<Step> steps = new ArrayList<>(List.of(
                new Step("Date on the cheque. This day is not counted.", d.date(), id("first_day"), d.field()),
                new Step("How a month ends: " + (corresponding ? "on the same date of the later month." : "one day before the same date of the later month."), null, id(corresponding ? "month_corresponding" : "month_day_before"), null),
                new Step(months + " months to present it.", six, id("presentation_months"), null),
                new Step(validity + " months before the bank treats it as out of date.", three, id("validity_months"), null),
                new Step("Last day: the earlier of the two.", last, null, null)));
            readings.addAll(limit(join(choice(dates, d), corresponding ? "Month ends on the same date" : "Month ends a day earlier"), steps, last, p, "Presented to the bank"));
        }
        time("presented_in_time", cheque, title, "Presented", readings);
    }

    private void notice(String cheque) {
        String title = "Demand notice sent in time";
        var memos = of(cheque, "RETURN_MEMO.memo_date", "COMPLAINT.return_memo_date");
        var sent = of(null, "POSTAL_PROOF.dispatch_date", "COMPLAINT.notice_dispatch_date");
        if (missing("notice_in_time", cheque, title, memos, "date of the return memo", sent, "date the notice was sent")) return;
        int days = rules.get("notice_days").value().get("days").asInt();
        List<Reading> readings = new ArrayList<>();
        for (Val m : memos) for (Val s : sent) {
            LocalDate last = m.date().plusDays(days);
            readings.addAll(limit(join(choice(memos, m), choice(sent, s)), List.of(
                new Step("Return memo. The days run from when the bank told the payee. The papers give no later day than this one, which is not counted.", m.date(), id("first_day"), m.field()),
                new Step(days + " days to send the notice.", last, id("notice_days"), null)), last, s, "Notice sent"));
        }
        time("notice_in_time", cheque, title, "Sent", readings);
    }

    private void serviceChecks() {
        String early = "Complaint not filed too early", late = "Complaint not filed late";
        var filed = of(null, "COMPLAINT.filing_date");
        List<Service> services = services();
        if (filed.isEmpty() || services.isEmpty()) {
            String why = filed.isEmpty() ? "The filing date is not among the confirmed facts." : "No confirmed paper says when the notice was received.";
            for (String[] c : new String[][] {{"not_too_early", early}, {"not_late", late}})
                add(c[0], null, c[1], why + " No date is assumed.", List.of(new Reading("", Outcome.UNCLEAR, null, List.of(new Step(why, null, null, null)))));
            return;
        }
        Val f = filed.getFirst();
        int days = rules.get("payment_days").value().get("days").asInt(), months = rules.get("complaint_months").value().get("months").asInt();
        List<Reading> first = new ArrayList<>(), second = new ArrayList<>();
        for (Service s : services) {
            LocalDate payBy = s.day().plusDays(days), cause = payBy.plusDays(1), last = monthsAfter(cause, months, true);
            Step pay = new Step(days + " days to pay. The day of receipt is not counted.", payBy, id("payment_days"), null);
            boolean tooEarly = !f.date().isAfter(payBy);
            first.add(new Reading(s.label(), tooEarly ? Outcome.FAIL : Outcome.PASS, payBy, List.of(s.step(), pay,
                new Step(tooEarly ? "Complaint filed before the time to pay had ended." : "Complaint filed after the time to pay had ended.", f.date(), id("early_complaint"), f.field()))));
            second.addAll(limit(s.label(), List.of(s.step(), pay,
                new Step("The right to complain arises the next day. This day is not counted.", cause, id("month_from_cause"), null),
                new Step(months + (months == 1 ? " month" : " months") + " to file. It ends on the same date of the next month, or on that month's last day if there is no such date.", last, id("complaint_months"), null)), last, f, "Complaint filed"));
        }
        Outcome e = combine(first);
        add("not_too_early", null, early, switch (e) {
            case PASS -> "Filed on " + SHORT.format(f.date()) + ". The time to pay ended on " + lastDays(first) + ".";
            case FAIL -> "Filed on " + SHORT.format(f.date()) + ", but the time to pay ran until " + lastDays(first) + ". A complaint filed too early cannot stand, though a fresh one may be possible.";
            case UNCLEAR -> "The answer depends on when the notice was received. Both counts are shown.";
        }, first);
        var condonation = of(null, "COMPLAINT.delay_condonation");
        if (combine(second) != Outcome.PASS) {
            Step ask = condonation.isEmpty() ? new Step("The confirmed facts show no request to excuse the delay.", null, id("late_complaint"), null)
                : new Step("The complaint asks for the delay to be excused. The court must decide that before it takes up the complaint.", null, id("late_complaint"), condonation.getFirst().field());
            second.replaceAll(r -> r.outcome() == Outcome.PASS ? r : new Reading(r.label(), r.outcome(), r.lastDay(), Stream.concat(r.steps().stream(), Stream.of(ask)).toList()));
        }
        time("not_late", null, late, "Filed", second);
    }

    private List<Service> services() {
        var status = of(null, "POSTAL_PROOF.delivery_status");
        var event = of(null, "POSTAL_PROOF.delivery_date");
        var sent = of(null, "POSTAL_PROOF.dispatch_date", "COMPLAINT.notice_dispatch_date");
        String text = status.isEmpty() ? "" : status.getFirst().value().toLowerCase(Locale.ENGLISH);
        boolean returned = text.contains("unclaimed") || text.contains("refus");
        boolean delivered = !returned && text.contains("delivered") && !text.matches(".*\\b(not|un|could)\\b.*|.*undelivered.*");
        List<Service> list = new ArrayList<>();
        if (returned && !event.isEmpty()) {
            Val e = event.getFirst();
            list.add(new Service("Received on the day it was returned", e.date(), new Step("Notice returned: " + status.getFirst().value() + ". Counted from this day.", e.date(), id("unclaimed_date"), e.field())));
            sent.stream().filter(s -> !s.date().isAfter(e.date())).min((a, b) -> a.date().compareTo(b.date())).ifPresent(s ->
                list.add(new Service("Received when post would normally arrive, at the earliest", s.date(), new Step("Notice posted. The law fixes no number of days for ordinary post, so the earliest possible day is tested.", s.date(), id("ordinary_post"), s.field()))));
        }
        List<Val> dates = delivered ? of(null, "POSTAL_PROOF.delivery_date", "COMPLAINT.notice_service_date") : of(null, "COMPLAINT.notice_service_date");
        for (Val d : dates) list.add(new Service(dates.size() + list.size() > 1 ? "Received on the date in the " + d.where() : "", d.date(), new Step("Notice received, according to the " + d.where() + ".", d.date(), null, d.field())));
        return list;
    }

    /** Compares a day with the last allowed day. If the court was closed on that last day, the later reading is shown too. */
    private List<Reading> limit(String label, List<Step> before, LocalDate last, Val done, String what) {
        LocalDate day = done.date();
        long late = ChronoUnit.DAYS.between(last, day);
        List<Step> steps = new ArrayList<>(before);
        Step end = new Step(what + (late > 0 ? ", " + count(late) + " after the last day." : late == 0 ? ", on the last day." : ", with " + count(-late) + " to spare."), day, null, done.field());
        if (late <= 0) { steps.add(end); return List.of(new Reading(label, Outcome.PASS, last, steps)); }
        if (!calendar.covers(last)) {
            steps.add(new Step("There is no court calendar for this last day, so it is not known whether the court was closed.", last, id("closed_last_day"), null));
            steps.add(end);
            return List.of(new Reading(label, Outcome.UNCLEAR, last, steps));
        }
        Optional<String> closed = calendar.closed(last);
        if (closed.isEmpty()) {
            steps.add(new Step("The court was open on the last day, so it does not move.", last, null, null));
            steps.add(end);
            return List.of(new Reading(label, Outcome.FAIL, last, steps));
        }
        Step shut = new Step("The court was closed on the last day: " + closed.get() + ".", last, null, null);
        Optional<LocalDate> next = calendar.nextOpen(last);
        steps.add(shut);
        if (next.isEmpty()) {
            steps.add(new Step("The court calendar ends before the next open day.", null, id("closed_last_day"), null));
            steps.add(end);
            return List.of(new Reading(label, Outcome.UNCLEAR, last, steps));
        }
        Step moved = new Step("If a closed last day moves, it moves to the next open day. The court calendar also stands in here for post offices and banks.", next.get(), id("closed_last_day"), null);
        if (day.isAfter(next.get())) { steps.add(moved); steps.add(end); return List.of(new Reading(label, Outcome.FAIL, last, steps)); }
        List<Step> strict = new ArrayList<>(steps), kind = new ArrayList<>(steps);
        strict.add(end);
        kind.add(moved);
        kind.add(new Step(what + ", in time on this count.", day, null, done.field()));
        return List.of(new Reading(join(label, "Closed last day does not move"), Outcome.FAIL, last, strict), new Reading(join(label, "Closed last day moves"), Outcome.PASS, next.get(), kind));
    }

    static LocalDate monthsAfter(LocalDate from, int months, boolean corresponding) {
        LocalDate end = from.plusMonths(months); // Java stops at the month's last day when the date doesn't exist
        return corresponding || end.getDayOfMonth() != from.getDayOfMonth() ? end : end.minusDays(1);
    }

    private void time(String key, String cheque, String title, String verb, List<Reading> readings) {
        String days = lastDays(readings), done = readings.getFirst().steps().stream().filter(s -> s.field() != null && s.date() != null).reduce((_, b) -> b).map(s -> SHORT.format(s.date())).orElse("");
        add(key, cheque, title, switch (combine(readings)) {
            case PASS -> verb + " on " + done + ". The last day was " + days + ".";
            case FAIL -> verb + " on " + done + ", after the last day, " + days + ".";
            case UNCLEAR -> "The answer depends on how the law or the papers are read. Every count is shown.";
        }, readings);
    }

    // ---- everything else ----

    private void returnReason(String cheque) {
        String title = "Reason for return is covered";
        var reasons = of(cheque, "RETURN_MEMO.return_reason", "COMPLAINT.return_reason");
        if (reasons.isEmpty()) { unclear("return_reason", cheque, title, "The reason for return is not among the confirmed facts."); return; }
        List<Reading> readings = new ArrayList<>();
        for (Val r : reasons) {
            String kind = REASONS.entrySet().stream().filter(e -> e.getValue().stream().anyMatch(w -> TextCheck.squash(r.value()).contains(TextCheck.squash(w)))).map(Map.Entry::getKey).findFirst().orElse("");
            boolean named = has("return_reasons", "named", kind), other = has("other_reasons", "also", kind);
            readings.add(new Reading(choice(reasons, r), named ? Outcome.PASS : Outcome.UNCLEAR, null, List.of(new Step("The bank's reason: " + r.value() + ". " + (named ? "The section names this reason."
                : other ? "The section does not name it. Case law can cover it, and the accused may bring evidence against it." : "It is not in the list of known reasons. A person must decide."), null, id(named || !other ? "return_reasons" : "other_reasons"), r.field()))));
        }
        add("return_reason", cheque, title, readings.getFirst().steps().getFirst().text(), readings);
    }

    private void demand(List<String> cheques) {
        String title = "Notice demands the cheque amount";
        Optional<BigDecimal> total = total(cheques);
        var asked = of(null, "DEMAND_NOTICE.amount_demanded");
        if (total.isEmpty() || asked.isEmpty()) { unclear("demand_amount", null, title, asked.isEmpty() ? "The amount demanded is not among the confirmed facts." : "The cheque amount is missing, or the papers give different amounts."); return; }
        int c = asked.getFirst().amount().compareTo(total.get());
        boolean paid = !of(null, "REPLY.amount_already_paid").isEmpty();
        String text = "Cheque total " + rupees(total.get()) + ". Notice demands " + rupees(asked.getFirst().amount()) + ". " + (c == 0 ? "They are the same."
            : c > 0 ? "Extra sums are allowed only if the notice also states the exact cheque amount separately. Check the notice."
            : paid ? "The notice asks for less, and a part payment is claimed. Whether such a notice is valid is not settled by the rules loaded here." : "The notice must demand the exact amount.");
        add("demand_amount", null, title, text, List.of(new Reading("", c == 0 ? Outcome.PASS : c > 0 || paid ? Outcome.UNCLEAR : Outcome.FAIL, null, List.of(new Step(text, null, id("demand_amount"), asked.getFirst().field())))));
    }

    private void partPayment() {
        if (facts.stream().noneMatch(f -> f.docType().equals("REPLY"))) return;
        var paid = of(null, "REPLY.amount_already_paid");
        boolean some = !paid.isEmpty() && paid.getFirst().amount().signum() > 0;
        String text = some ? "The reply says " + rupees(paid.getFirst().amount()) + " was already paid. If that was after the cheque was written and before it was presented, the cheque no longer showed the debt. The date of payment is needed."
            : "The confirmed reply does not mention a part payment.";
        add("part_payment", null, "No part payment to look into", text, List.of(new Reading("", some ? Outcome.UNCLEAR : Outcome.PASS, null, List.of(new Step(text, null, id("part_payment"), some ? paid.getFirst().field() : null)))));
    }

    private void company() {
        var name = of(null, "COMPLAINT.accused_name", "CHEQUE.drawer_name");
        if (name.stream().noneMatch(n -> n.value().matches("(?iu).*(\\b(ltd|limited|llp|pvt|private|company|co|corporation|partners|enterprises|firm)\\b|कंपनी|लिमिटेड|फर्म).*"))) return;
        String text = "The accused looks like a company or firm. The facts read so far do not say who was in charge of its business. A person must check the complaint for that.";
        add("company", null, "Company accused: people in charge named", text, List.of(new Reading("", Outcome.UNCLEAR, null, List.of(new Step(text, null, id("company"), name.getFirst().field())))));
    }

    private void jurisdiction() {
        String title = "Filed in the right court";
        var branch = of(null, "COMPLAINT.complainant_bank_branch");
        if (branch.isEmpty()) { unclear("jurisdiction", null, title, "The complainant's bank branch is not among the confirmed facts."); return; }
        String text = TextCheck.squash(branch.getFirst().value());
        Function<String, Boolean> named = c -> PLACES.getOrDefault(c, List.of()).stream().anyMatch(p -> text.contains(TextCheck.squash(p)));
        boolean here = named.apply(court), elsewhere = PLACES.keySet().stream().filter(c -> !c.equals(court)).anyMatch(named::apply);
        Outcome o = here && !elsewhere ? Outcome.PASS : elsewhere && !here ? Outcome.FAIL : Outcome.UNCLEAR;
        String say = "The complainant's account is at: " + branch.getFirst().value() + ". " + switch (o) {
            case PASS -> "That is in this court's city. This does not check which court complex within the city.";
            case FAIL -> "That is in another court's city.";
            case UNCLEAR -> "The city is not clear from this. A person must check.";
        };
        add("jurisdiction", null, title, say, List.of(new Reading("", o, null, List.of(new Step(say, null, id("jurisdiction"), branch.getFirst().field())))));
    }

    private void papersComplete(List<String> cheques) {
        List<String> gone = new ArrayList<>();
        for (String type : PAPERS.keySet()) {
            if (type.equals("REPLY") || type.equals("OTHER_PAPER")) continue;
            if (type.equals("CHEQUE") || type.equals("RETURN_MEMO")) { for (String c : cheques) if (documents(type, c).isEmpty()) gone.add(PAPERS.get(type) + " for cheque " + c); }
            else if (facts.stream().noneMatch(f -> f.docType().equals(type))) gone.add(PAPERS.get(type));
        }
        String text = (gone.isEmpty() ? "The usual papers are all here." : "Not found among confirmed papers: " + String.join(", ", gone) + ".") + (unconfirmedPapers > 0 ? " " + unconfirmedPapers + (unconfirmedPapers == 1 ? " paper is" : " papers are") + " still to be confirmed." : "");
        add("papers_complete", null, "Usual papers present", text, List.of(new Reading("", unconfirmedPapers > 0 ? Outcome.UNCLEAR : gone.isEmpty() ? Outcome.PASS : Outcome.FAIL, null, List.of(new Step(text, null, null, null)))));
    }

    private void papersAgree(List<String> cheques) {
        List<Step> clashes = new ArrayList<>();
        for (String c : cheques) {
            clash(clashes, "Cheque date", of(c, "CHEQUE.cheque_date", "COMPLAINT.cheque_date"), false);
            clash(clashes, "Cheque amount", of(c, "CHEQUE.amount_figures", "COMPLAINT.cheque_amount", "RETURN_MEMO.amount"), false);
            clash(clashes, "Return memo date", of(c, "RETURN_MEMO.memo_date", "COMPLAINT.return_memo_date"), false);
            clash(clashes, "Reason for return", of(c, "RETURN_MEMO.return_reason", "COMPLAINT.return_reason"), true);
        }
        clash(clashes, "Notice date", of(null, "DEMAND_NOTICE.notice_date", "COMPLAINT.notice_date"), false);
        clash(clashes, "Date sent", of(null, "POSTAL_PROOF.dispatch_date", "COMPLAINT.notice_dispatch_date"), false);
        clash(clashes, "Accused", of(null, "COMPLAINT.accused_name", "CHEQUE.drawer_name", "DEMAND_NOTICE.addressee_name", "POSTAL_PROOF.addressee_name"), true);
        clash(clashes, "Complainant", of(null, "COMPLAINT.complainant_name", "CHEQUE.payee_name"), true);
        List<Service> services = services();
        if (services.stream().anyMatch(s -> s.label().startsWith("Received on the date"))) for (Service s : services) clashes.add(s.step());
        for (Fact f : facts) if (f.key().equals("cheque_number") && !f.docType().equals("COMPLAINT") && cheques.stream().noneMatch(c -> same(c, f.value()))) clashes.add(new Step("The " + PAPERS.get(f.docType()) + " gives cheque number " + f.value() + ", which is not in the complaint. It is left out of the checks.", null, null, f.id()));
        String text = clashes.isEmpty() ? "Names, dates and amounts match wherever two papers give the same detail." : "Papers disagree. Each version is listed, and time limits are worked out for each.";
        add("papers_agree", null, "Papers agree with each other", text, List.of(new Reading("", clashes.isEmpty() ? Outcome.PASS : Outcome.UNCLEAR, null, clashes.isEmpty() ? List.of(new Step(text, null, null, null)) : clashes)));
    }

    private static void clash(List<Step> to, String what, List<Val> vals, boolean partial) {
        if (vals.size() < 2 || partial && vals.stream().allMatch(v -> related(v.value(), vals.getFirst().value()))) return;
        for (Val v : vals) to.add(new Step(what + " in the " + v.where() + ": " + v.value(), null, null, v.field()));
    }
    private static boolean related(String a, String b) { String x = TextCheck.squash(a), y = TextCheck.squash(b); return x.contains(y) || y.contains(x); }

    private void inOrder(List<String> cheques) {
        List<Step> wrong = new ArrayList<>();
        for (String c : cheques.isEmpty() ? Collections.singletonList((String) null) : cheques) {
            String[] names = {"cheque date", "date presented", "return memo", "date the notice was sent", "filing date"};
            List<List<Val>> all = List.of(of(c, "CHEQUE.cheque_date", "COMPLAINT.cheque_date"), of(c, "RETURN_MEMO.presentation_date"), of(c, "RETURN_MEMO.memo_date"), of(null, "POSTAL_PROOF.dispatch_date"), of(null, "COMPLAINT.filing_date"));
            int prev = -1;
            for (int i = 0; i < names.length; i++) {
                if (all.get(i).isEmpty()) continue;
                if (prev >= 0 && all.get(i).getFirst().date().isBefore(all.get(prev).getFirst().date()))
                    wrong.add(new Step("The " + names[i] + " is earlier than the " + names[prev] + ", " + SHORT.format(all.get(prev).getFirst().date()) + ".", all.get(i).getFirst().date(), null, all.get(i).getFirst().field()));
                prev = i;
            }
        }
        String text = wrong.isEmpty() ? "Each event comes after the one before it." : "Some dates are out of order. Check them against the papers.";
        add("dates_in_order", null, "Dates are in a possible order", text, List.of(new Reading("", wrong.isEmpty() ? Outcome.PASS : Outcome.UNCLEAR, null, wrong.isEmpty() ? List.of(new Step(text, null, null, null)) : wrong)));
    }

    // ---- settlement ----

    /** What settling would cost at each stage. Empty when the cheque amount is missing or disputed between papers. */
    List<Stage> settlement(Rule costs) {
        Optional<BigDecimal> total = total(cheques());
        List<Stage> list = new ArrayList<>();
        if (total.isEmpty()) return list;
        for (JsonNode s : costs.value().get("stages")) {
            BigDecimal percent = s.get("percent").decimalValue(), extra = total.get().multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            list.add(new Stage(s.get("when").asString(), percent, extra, total.get().add(extra).setScale(2, RoundingMode.HALF_UP)));
        }
        return list;
    }

    private Optional<BigDecimal> total(List<String> cheques) {
        BigDecimal sum = BigDecimal.ZERO;
        for (String c : cheques) {
            var a = of(c, "CHEQUE.amount_figures", "COMPLAINT.cheque_amount");
            if (a.size() != 1) return Optional.empty();
            sum = sum.add(a.getFirst().amount());
        }
        return cheques.isEmpty() ? Optional.empty() : Optional.of(sum);
    }

    // ---- which law applies ----

    /** Old or new procedure and evidence law, by the filing date, and what follows from it. */
    List<Item> applicable() {
        List<Item> list = new ArrayList<>();
        var filed = of(null, "COMPLAINT.filing_date");
        if (filed.isEmpty()) {
            String why = "The filing date is not among the confirmed facts, so the old law and the new law are both possible. No date is assumed.";
            list.add(new Item("procedure_law", "Procedure law", "Not known", List.of(new Step(why, null, id("procedure_law"), null))));
            list.add(new Item("evidence_law", "Evidence law", "Not known", List.of(new Step(why, null, id("evidence_law"), null))));
            return list;
        }
        Val f = filed.getFirst();
        for (String key : List.of("procedure_law", "evidence_law")) {
            JsonNode v = rules.get(key).value();
            LocalDate start = LocalDate.parse(v.get("new_from").asString());
            boolean old = f.date().isBefore(start);
            list.add(new Item(key, key.equals("procedure_law") ? "Procedure law" : "Evidence law", v.get(old ? "old" : "new").asString(), List.of(
                new Step("Complaint filed.", f.date(), null, f.field()), new Step("The new law began.", start, id(key), null),
                new Step(old ? "The case was filed before that day, so it was already pending and stays under the old law." : "The case was not pending before that day, so the new law applies.", null, !old && key.equals("procedure_law") && rules.containsKey("section_map") ? id("section_map") : null, null))));
        }
        boolean old = f.date().isBefore(LocalDate.parse(rules.get("evidence_law").value().get("new_from").asString()));
        point(list, old ? "certificate_old" : "certificate_new", "Certificate for electronic records", old ? "Section 65B(4), Evidence Act" : "Section 63(4), BSA", old ? "Signed by a person in a responsible position over the device." : "Two signatures: the person in charge of the device, and an expert. The form is in the Schedule.");
        if (!old) point(list, "no_hearing_first", "Hearing the accused before taking up the complaint", "Not required", "The general rule in the new Code requires it. The Supreme Court has said it does not apply to section 138 complaints.");
        Optional<BigDecimal> total = total(cheques());
        if (rules.containsKey("interim_compensation")) {
            BigDecimal percent = rules.get("interim_compensation").value().get("max_percent").decimalValue();
            point(list, "interim_compensation", "Interim compensation during the trial", "Up to " + percent + "%" + total.map(t -> ", " + rupees(t.multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.DOWN))).orElse(""), "The court may order it once the accused pleads not guilty. It does not have to, and must give reasons.");
        }
        if (rules.containsKey("appeal_deposit"))
            point(list, "appeal_deposit", "Deposit if the drawer appeals a conviction", "At least " + rules.get("appeal_deposit").value().get("min_percent").asInt() + "% of the fine or compensation", "The appeal court may order it.");
        return list;
    }
    private void point(List<Item> list, String key, String title, String answer, String why) { list.add(new Item(key, title, answer, List.of(new Step(why, null, id(key), null)))); }

    // ---- helpers ----

    /** Different values for one detail, best source first. With a cheque number, only papers about that cheque. */
    private List<Val> of(String cheque, String... sources) {
        List<Val> vals = new ArrayList<>();
        for (String source : sources) {
            String type = source.substring(0, source.indexOf('.')), key = source.substring(source.indexOf('.') + 1);
            for (Fact f : facts) {
                if (!f.docType().equals(type) || !f.key().equals(key)) continue;
                if (cheque != null && !(type.equals("COMPLAINT") ? complaintItems(cheque).contains(f.item()) : documents(type, cheque).contains(f.documentId()))) continue;
                boolean amount = key.contains("amount");
                if (vals.stream().noneMatch(v -> amount ? v.amount().compareTo(new BigDecimal(f.value())) == 0 : same(v.value(), f.value()))) vals.add(new Val(f.value(), PAPERS.get(type), f.id()));
            }
        }
        return vals;
    }

    private List<Integer> complaintItems(String cheque) { return facts.stream().filter(f -> f.docType().equals("COMPLAINT") && f.key().equals("cheque_number") && same(f.value(), cheque)).map(Fact::item).toList(); }

    /** Papers that carry this cheque's number, or no number at all when the case has only one cheque. */
    private List<UUID> documents(String type, String cheque) {
        List<UUID> list = new ArrayList<>();
        for (Fact f : facts) {
            if (!f.docType().equals(type) || list.contains(f.documentId())) continue;
            Optional<String> number = facts.stream().filter(x -> x.documentId().equals(f.documentId()) && x.key().equals("cheque_number")).map(Fact::value).findFirst();
            if (number.map(n -> same(n, cheque)).orElse(cheques().size() == 1)) list.add(f.documentId());
        }
        return list;
    }

    private static boolean same(String a, String b) { return TextCheck.squash(a).equals(TextCheck.squash(b)); }
    private UUID id(String rule) { return rules.get(rule).id(); }
    private boolean has(String rule, String list, String kind) { for (JsonNode n : rules.get(rule).value().get(list)) if (n.asString().equals(kind)) return true; return false; }
    private static String choice(List<Val> all, Val v) { return all.size() < 2 ? "" : "Date or value in the " + v.where(); }
    private static String join(String a, String b) { return a.isEmpty() ? b : b.isEmpty() ? a : a + ". " + b; }
    private static String count(long days) { return days + (days == 1 ? " day" : " days"); }
    static String date(LocalDate d) { return LONG.format(d); }
    private static String lastDays(List<Reading> r) { return String.join(" or ", r.stream().map(Reading::lastDay).distinct().sorted().map(SHORT::format).toList()); }

    static Outcome combine(List<Reading> readings) {
        List<Outcome> o = readings.stream().map(Reading::outcome).distinct().toList();
        return o.size() == 1 ? o.getFirst() : Outcome.UNCLEAR;
    }

    static String rupees(BigDecimal n) {
        String s = n.setScale(2, RoundingMode.HALF_UP).toPlainString(), whole = s.substring(0, s.length() - 3);
        return "₹" + whole.replaceAll("(?<=\\d)(?=(\\d\\d)+\\d$)", ",") + (s.endsWith(".00") ? "" : s.substring(s.length() - 3));
    }

    private boolean missing(String key, String cheque, String title, List<Val> a, String aName, List<Val> b, String bName) {
        if (!a.isEmpty() && !b.isEmpty()) return false;
        unclear(key, cheque, title, "The " + (a.isEmpty() ? aName : bName) + " is not among the confirmed facts. No date is assumed.");
        return true;
    }
    private void unclear(String key, String cheque, String title, String why) { add(key, cheque, title, why, List.of(new Reading("", Outcome.UNCLEAR, null, List.of(new Step(why, null, null, null))))); }
    private void add(String key, String cheque, String title, String summary, List<Reading> readings) { out.add(new Result(key, cheque, title, combine(readings), summary, List.copyOf(readings))); }
}
