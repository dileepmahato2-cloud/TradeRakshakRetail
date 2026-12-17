package com.traderakshak.service;

import com.traderakshak.broker.BrokerModels.ListedOption;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Which expiry is the far month, and which listed options are kept (owner: only the ones that traded). */
class OptionDailyTradeServiceTest {

    @Test
    void theFarMonthIsTheThirdListedExpiry() {
        LocalDate dec = LocalDate.of(2026, 12, 29), jan = LocalDate.of(2027, 1, 26), feb = LocalDate.of(2027, 2, 23);
        assertEquals(feb, OptionDailyTradeService.farMonth(List.of(jan, feb, dec)));
        // Only two listed (a new stock): the farthest there is.
        assertEquals(jan, OptionDailyTradeService.farMonth(List.of(dec, jan)));
        assertNull(OptionDailyTradeService.farMonth(List.of()));
        assertNull(OptionDailyTradeService.farMonth(null));
    }

    @Test
    void anExpiryLessThanTwoMonthsAheadIsNotTheFarMonth() {
        LocalDate dec16 = LocalDate.of(2026, 12, 16), dec30 = LocalDate.of(2026, 12, 30);
        assertTrue(OptionDailyTradeService.farEnough(dec16, LocalDate.of(2027, 2, 23)));
        // An out-of-date stock list whose farthest expiry is January: refused, not stored as the far month.
        assertFalse(OptionDailyTradeService.farEnough(dec16, LocalDate.of(2027, 1, 25)));
        // After the December expiry the far month is March; February is still two months ahead of December.
        assertTrue(OptionDailyTradeService.farEnough(dec30, LocalDate.of(2027, 3, 30)));
        assertFalse(OptionDailyTradeService.farEnough(dec16, null));
    }

    @Test
    void aRunThatHangsIsStoppedAndTheDayCanBeTriedAgain() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OptionStrikeService options = mock(OptionStrikeService.class);
        CountDownLatch inside = new CountDownLatch(1), interrupted = new CountDownLatch(1);
        when(options.universe()).thenAnswer(a -> {
            inside.countDown();
            try { Thread.sleep(60_000); } catch (InterruptedException e) { interrupted.countDown(); }
            throw new IllegalStateException("stopped");
        }).thenReturn(List.of());
        OptionDailyTradeService s = new OptionDailyTradeService(jdbc, options, null);
        LocalDate day = LocalDate.of(2026, 12, 17);

        Thread hung = new Thread(() -> s.capture(day, null));
        hung.start();
        assertTrue(inside.await(5, TimeUnit.SECONDS));
        assertEquals(true, s.dates().get("running"), "busy while the call hangs");

        s.watchdog();                       // within the limit: left alone
        assertEquals(true, s.dates().get("running"));
        s.limitMs = 0;
        s.watchdog();                       // past the limit: stopped and recorded
        assertTrue(interrupted.await(5, TimeUnit.SECONDS), "the hung thread is interrupted");
        verify(jdbc).update(contains("status = 'FAILED'"), contains("did not finish"), eq(java.sql.Date.valueOf(day)));
        assertEquals(false, s.dates().get("running"), "the day is free to be tried again");
        hung.join(5000);

        s.capture(day, null);               // a new run starts (and fails on the empty stock list)
        verify(options, times(2)).universe();
    }

    @Test
    void onlyContractsThatTradedAreKept() {
        List<ListedOption> listed = List.of(
            new ListedOption("PIDILITIND", "CE", 1840, "1", 500, 52.5, 1000.0, 500.0),   // traded: kept
            new ListedOption("PIDILITIND", "PE", 1840, "2", 500, 40.0, 500.0, 0.0),      // OI but no trade today
            new ListedOption("PIDILITIND", "CE", 1900, "3", 500, null, null, null),      // never traded
            new ListedOption("PIDILITIND", "FUT", 0, "4", 500, 1850.0, 9000.0, 900.0));  // not an option
        List<ListedOption> kept = OptionDailyTradeService.qualified(listed);
        assertEquals(1, kept.size());
        assertEquals(1840, kept.get(0).strike());
        assertEquals("CE", kept.get(0).optionType());
    }
}
