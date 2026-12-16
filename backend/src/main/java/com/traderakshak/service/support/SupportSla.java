package com.traderakshak.service.support;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.function.Predicate;

/**
 * Due times for support tickets (design section 5 and C5). P1 runs on a 24x7 clock; the others on business
 * hours: Monday to Friday 09:00-18:00 IST, on days the given calendar says are working days (NSE holidays out).
 * Pure: no database, no clock of its own, so it can be tested.
 */
public final class SupportSla {

    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public static final LocalTime OPEN = LocalTime.of(9, 0), CLOSE = LocalTime.of(18, 0);
    public static final int DAY_MINUTES = 540;

    private final Predicate<LocalDate> workingDay;

    /** @param workingDay true for a day support works (weekends are always off) */
    public SupportSla(Predicate<LocalDate> workingDay) {
        this.workingDay = d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && workingDay.test(d);
    }

    /** The moment {@code minutes} of the given clock have passed after {@code from}. */
    public Instant add(Instant from, int minutes, boolean twentyFourSeven) {
        if (twentyFourSeven) return from.plus(Duration.ofMinutes(minutes));
        ZonedDateTime t = start(from.atZone(IST));
        long left = minutes;
        while (true) {
            ZonedDateTime close = t.with(CLOSE);
            long today = Duration.between(t, close).toMinutes();
            if (left <= today) return t.plusMinutes(left).toInstant();
            left -= today;
            t = nextOpen(t.toLocalDate());
        }
    }

    /** Clock minutes between two moments; negative when {@code to} is before {@code from}. */
    public long between(Instant from, Instant to, boolean twentyFourSeven) {
        if (twentyFourSeven) return Duration.between(from, to).toMinutes();
        if (to.isBefore(from)) return -between(to, from, false);
        ZonedDateTime t = start(from.atZone(IST)), end = to.atZone(IST);
        long sum = 0;
        while (t.isBefore(end)) {
            ZonedDateTime close = t.with(CLOSE);
            ZonedDateTime stop = end.isBefore(close) ? end : close;
            if (stop.isAfter(t)) sum += Duration.between(t, stop).toMinutes();
            if (!end.isAfter(close)) break;
            t = nextOpen(t.toLocalDate());
        }
        return sum;
    }

    /** The first working moment at or after {@code z}. */
    private ZonedDateTime start(ZonedDateTime z) {
        LocalDate d = z.toLocalDate();
        if (workingDay.test(d)) {
            if (z.toLocalTime().isBefore(OPEN)) return z.with(OPEN).withSecond(0).withNano(0);
            if (z.toLocalTime().isBefore(CLOSE)) return z;
        }
        return nextOpen(d);
    }

    private ZonedDateTime nextOpen(LocalDate after) {
        LocalDate d = after.plusDays(1);
        for (int i = 0; i < 60 && !workingDay.test(d); i++) d = d.plusDays(1);
        return d.atTime(OPEN).atZone(IST);
    }

    /** Impact chosen by the raiser suggests the priority (design C5); the executive confirms it. */
    public static String suggestPriority(String impact) {
        return switch (impact == null ? "" : impact) {
            case "MANY_BLOCKED", "SECURITY" -> "P1";
            case "BLOCKED" -> "P2";
            case "WORKAROUND" -> "P3";
            default -> "P4";
        };
    }
}
