package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class DataCentreServiceTest {

    @Test
    void dailyBacksUpYesterday() {
        var p = DataCentreService.periodFor("DAILY", LocalDate.of(2026, 12, 17));
        assertThat(p.key()).isEqualTo("2026-12-16");
        assertThat(p.from()).isEqualTo(LocalDate.of(2026, 12, 16));
        assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 16));
    }

    @Test
    void weeklyBacksUpThePreviousMondayToSunday() {
        // Thursday 17 Dec 2026: the last finished week is Mon 7 to Sun 13 Dec.
        var p = DataCentreService.periodFor("WEEKLY", LocalDate.of(2026, 12, 17));
        assertThat(p.from()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 13));
        // On a Monday the week that ended yesterday is the one taken.
        var mon = DataCentreService.periodFor("WEEKLY", LocalDate.of(2026, 12, 14));
        assertThat(mon.from()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(mon.to()).isEqualTo(LocalDate.of(2026, 12, 13));
    }

    @Test
    void monthlyBacksUpThePreviousMonth() {
        var p = DataCentreService.periodFor("MONTHLY", LocalDate.of(2027, 1, 1));
        assertThat(p.key()).isEqualTo("2026-12");
        assertThat(p.from()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    void periodKeyIsStableWithinThePeriod() {
        // The schedule runs once per period: every day of a week names the same weekly period.
        assertThat(DataCentreService.periodFor("WEEKLY", LocalDate.of(2026, 12, 15)).key())
            .isEqualTo(DataCentreService.periodFor("WEEKLY", LocalDate.of(2026, 12, 20)).key());
        assertThat(DataCentreService.periodFor("MONTHLY", LocalDate.of(2026, 12, 2)).key())
            .isEqualTo(DataCentreService.periodFor("MONTHLY", LocalDate.of(2026, 12, 31)).key());
    }

    @Test
    void screensGetBusinessLabelsNotTableNames() {
        assertThat(DataCentreService.label("broker_market_candles")).isEqualTo("Stock and F&O candles");
        assertThat(DataCentreService.label("stock_master")).isEqualTo("Instrument master");
        assertThat(DataCentreService.label("some_new_table")).isEqualTo("Some new table");
    }

    @Test
    void sizesAreHumanReadable() {
        assertThat(DataCentreService.human(512L)).isEqualTo("512 B");
        assertThat(DataCentreService.human(2_147_483_648L)).isEqualTo("2.0 GB");
        assertThat(DataCentreService.human(null)).isNull();
    }
}
