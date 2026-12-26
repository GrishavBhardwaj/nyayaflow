package nyayaflow;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** One court's working days. It knows nothing outside the periods it was given, and says so. */
record CourtCalendar(List<Week> weeks, Map<LocalDate, Day> days) {
    /** The weekly holidays for a period. closedSaturdays: 2 means the second Saturday of the month. */
    record Week(LocalDate from, LocalDate to, Set<Integer> closedSaturdays) {}
    /** A listed day: a holiday, or a sitting day that would normally have been one. */
    record Day(String name, boolean open) {}

    boolean covers(LocalDate d) { return week(d).isPresent(); }

    /** Why the court was closed that day, or empty if it sat. Only ask about days it covers. */
    Optional<String> closed(LocalDate d) {
        Week week = week(d).orElseThrow(() -> new IllegalArgumentException("No court calendar for " + d));
        Day listed = days.get(d);
        if (listed != null) return listed.open() ? Optional.empty() : Optional.of(listed.name());
        if (d.getDayOfWeek() == DayOfWeek.SUNDAY) return Optional.of("Sunday");
        int nth = (d.getDayOfMonth() - 1) / 7 + 1;
        if (d.getDayOfWeek() == DayOfWeek.SATURDAY && week.closedSaturdays().contains(nth)) return Optional.of(nth == 2 ? "second Saturday" : nth == 4 ? "fourth Saturday" : "Saturday holiday");
        return Optional.empty();
    }

    /** The first open day after d, or empty when the calendar runs out first. */
    Optional<LocalDate> nextOpen(LocalDate d) {
        for (LocalDate n = d.plusDays(1); covers(n); n = n.plusDays(1)) if (closed(n).isEmpty()) return Optional.of(n);
        return Optional.empty();
    }

    private Optional<Week> week(LocalDate d) { return weeks.stream().filter(w -> !d.isBefore(w.from()) && !d.isAfter(w.to())).findFirst(); }
}
