package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The daily fold's INSERT must agree with the table it writes to.
 *
 * <p>It did not, and nothing noticed for as long as the statement existed. {@code interval_key}
 * is an INTEGER column and the SELECT handed it the string {@code 'DAY'}, so PostgreSQL rejected
 * every execution with "invalid input syntax for type integer". The only trace was one warn line
 * from the surrounding catch, so the fold reported no rows written and that looked exactly like
 * "there was nothing to fold". It had never written a row.
 *
 * <p>A second fault sat behind the first. The broker's own daily bars are stamped
 * {@code T00:00:00}; this wrote {@code T15:30:00}. Both columns belong to the conflict key, so
 * even with the cast corrected a folded bar could not collide with an official one - it would
 * have inserted a SECOND daily row for the same symbol and session, and the
 * {@code ON CONFLICT ... DO NOTHING} guard, whose entire purpose is to never overwrite the
 * broker's bar, would never once have fired. Two daily rows for one day is worse than the hole
 * the fold exists to fill: every reader that takes "the" daily bar then picks one arbitrarily.
 *
 * <p>These assertions are positional, so they also catch the ordinary way such a statement rots:
 * a column added to one list and not the other.
 */
class DailyFoldStatementTest {

    private static final String SQL = LiveCandleAggregator.DAILY_FOLD_SQL;

    /** Top-level comma split, blind to commas inside quotes or parentheses. */
    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') quoted = !quoted;
            else if (!quoted && c == '(') depth++;
            else if (!quoted && c == ')') depth--;
            else if (!quoted && depth == 0 && c == ',') {
                out.add(s.substring(start, i).trim());
                start = i + 1;
            }
        }
        out.add(s.substring(start).trim());
        return out;
    }

    private static List<String> columns() {
        int open = SQL.indexOf('(');
        int close = SQL.indexOf(") SELECT");
        assertTrue(open > 0 && close > open, "could not locate the column list");
        return splitTopLevel(SQL.substring(open + 1, close));
    }

    private static List<String> projection() {
        int from = SQL.indexOf("FROM (");
        int select = SQL.indexOf("SELECT z.broker_name");
        assertTrue(select > 0 && from > select, "could not locate the SELECT projection");
        return splitTopLevel(SQL.substring(select + "SELECT".length(), from));
    }

    @Test
    @DisplayName("every column has exactly one value")
    void arityMatches() {
        assertEquals(columns().size(), projection().size(),
            "the column list and the SELECT list have drifted apart - "
          + "columns=" + columns() + " values=" + projection());
    }

    @Test
    @DisplayName("interval_key receives an integer, not a quoted string")
    void intervalKeyIsNumeric() {
        int i = columns().indexOf("interval_key");
        assertTrue(i >= 0, "interval_key is no longer in the column list");
        String value = projection().get(i);
        assertFalse(value.startsWith("'"),
            "interval_key is an INTEGER column; a quoted literal makes every insert throw. Got: " + value);
        assertDoesNotThrow(() -> Integer.parseInt(value),
            "interval_key must be an integer literal. Got: " + value);
    }

    @Test
    @DisplayName("candle_time shares the broker's stamp, so the conflict guard can fire")
    void candleTimeMatchesOfficialBars() {
        int i = columns().indexOf("candle_time");
        assertTrue(i >= 0, "candle_time is no longer in the column list");
        String value = projection().get(i);
        assertTrue(value.contains("T00:00:00"),
            "a folded bar stamped differently from the broker's own can never collide with it, "
          + "so DO NOTHING cannot protect the official row and a duplicate daily row is inserted. "
          + "Got: " + value);
    }

    @Test
    @DisplayName("the statement still refuses to overwrite the broker's own bar")
    void guardIsStillThere() {
        assertTrue(SQL.contains("DO NOTHING"),
            "the fold must never overwrite a daily bar fetched from the broker");
    }
}
