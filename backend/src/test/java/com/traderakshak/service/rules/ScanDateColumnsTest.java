package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Strategy Builder's two date columns.
 *
 * <p>Date is the day the strategy was run on the exchange (IST). The server runs on UTC, so between 00:00 and
 * 05:30 IST the UTC date is still yesterday: the column must not follow it.
 *
 * <p>Qualify Date is the first day of the stock's current unbroken run of met candles, as the engine found it
 * ({@code since}); candle times are the IST wall clock written as UTC, so the date is read in UTC, never shifted.
 */
class ScanDateColumnsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static String runAt(String utcInstant) {
        return RuleScanService.runDate(Clock.fixed(Instant.parse(utcInstant), ZoneOffset.UTC));
    }

    @Test
    void dateIsTheIstDayEvenWhenUtcIsStillYesterday() {
        assertThat(runAt("2026-12-21T18:29:59Z")).isEqualTo("2026-12-21");  // 23:59:59 IST
        assertThat(runAt("2026-12-21T18:30:00Z")).isEqualTo("2026-12-22");  // 00:00 IST, UTC says the 21st
        assertThat(runAt("2026-12-21T23:59:00Z")).isEqualTo("2026-12-22");  // 05:29 IST
        assertThat(runAt("2026-12-22T00:00:00Z")).isEqualTo("2026-12-22");  // 05:30 IST
        assertThat(runAt("2026-12-22T10:00:00Z")).isEqualTo("2026-12-22");  // 15:30 IST, the close
    }

    @Test
    void dateCrossesTheYearInIst() {
        assertThat(runAt("2026-12-31T18:30:00Z")).isEqualTo("2027-01-01");
    }

    private static JsonNode row(boolean met, Long sinceMs) throws Exception {
        return JSON.readTree("{\"symbol\":\"TCS\",\"met\":" + met + (sinceMs == null ? "" : ",\"since\":" + sinceMs) + "}");
    }

    /** A daily candle's start, as the engine writes it: midnight of that day, IST wall clock written as UTC. */
    private static long candle(String day) {
        return LocalDate.parse(day).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    @Test
    void qualifyDateIsTheFirstCandleOfTheRun() throws Exception {
        assertThat(RuleScanService.qualifyDate(row(true, candle("2026-12-18")))).isEqualTo("2026-12-18");
    }

    @Test
    void qualifyDateIsNotShiftedByTheServersZone() throws Exception {
        // 09:15 candle of an intraday run: still that day, never the day before.
        long t = LocalDate.parse("2026-12-21").atTime(9, 15).toInstant(ZoneOffset.UTC).toEpochMilli();
        assertThat(RuleScanService.qualifyDate(row(true, t))).isEqualTo("2026-12-21");
    }

    @Test
    void noQualifyDateForAStockNotMetOrWithoutARun() throws Exception {
        assertThat(RuleScanService.qualifyDate(row(false, candle("2026-12-18")))).isNull();
        assertThat(RuleScanService.qualifyDate(row(true, null))).isNull();
    }
}
