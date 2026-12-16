package com.traderakshak.service.distribution;

import com.traderakshak.service.support.SupportException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 9 money rules that need no database. */
class DistributionRulesTest {

    static BigDecimal d(String s) { return new BigDecimal(s); }

    @Test
    void percentFixedAndCap() {
        assertEquals(d("1500.00"), DistributionService.ruleAmount("PERCENT", d("15"), null, d("10000")));
        assertEquals(d("1000.00"), DistributionService.ruleAmount("PERCENT", d("15"), d("1000"), d("10000")));
        assertEquals(d("250.00"), DistributionService.ruleAmount("FIXED", d("250"), null, d("10000")));
        assertEquals(d("0.33"), DistributionService.ruleAmount("PERCENT", d("3.3333"), null, d("10")));
    }

    @Test
    void financialYearRunsAprilToMarch() {
        assertEquals("2026-27", DistributionService.fy(LocalDate.of(2026, 12, 16)));
        assertEquals("2025-26", DistributionService.fy(LocalDate.of(2026, 3, 31)));
        assertEquals("2026-27", DistributionService.fy(LocalDate.of(2026, 4, 1)));
        assertEquals("2099-00", DistributionService.fy(LocalDate.of(2099, 5, 1)));
    }

    @Test
    void tdsStartsOnlyAboveTheYearlyThresholdAndThenCatchesUp() {
        BigDecimal[] under = DistributionService.tds(d("0"), d("0"), d("15000"), d("20000"), d("2"));
        assertEquals(0, under[1].signum());
        // Second statement crosses 20,000: the whole year (15,000 + 10,000) is taxed now.
        BigDecimal[] cross = DistributionService.tds(d("15000"), d("0"), d("10000"), d("20000"), d("2"));
        assertEquals(d("25000.00"), cross[0]);
        assertEquals(d("500.00"), cross[1]);
        // Third statement: only its own income.
        BigDecimal[] after = DistributionService.tds(d("25000"), d("25000"), d("4000"), d("20000"), d("2"));
        assertEquals(d("4000.00"), after[0]);
        assertEquals(d("80.00"), after[1]);
        // A statement of only reversals takes no TDS and never a negative one.
        BigDecimal[] back = DistributionService.tds(d("29000"), d("29000"), d("-1000"), d("20000"), d("2"));
        assertEquals(0, back[1].signum());
        // Rounded to the rupee.
        assertEquals(d("21.00"), DistributionService.tds(d("0"), d("0"), d("1025"), d("0"), d("2"))[1]);
    }

    @Test
    void inputsAreChecked() {
        assertEquals("PLAN_PRO", DistributionService.product(" plan_pro "));
        assertThrows(SupportException.class, () -> DistributionService.product("x"));
        assertThrows(SupportException.class, () -> DistributionService.product("PLAN PRO;"));
        assertThrows(SupportException.class, () -> DistributionService.money("0", "A"));
        assertThrows(SupportException.class, () -> DistributionService.money("-5", "A"));
        assertThrows(SupportException.class, () -> DistributionService.pct("101", "A"));
        assertTrue(DistributionService.referralCode().matches("D[A-HJ-NP-Z2-9]{7}"));
    }
}
