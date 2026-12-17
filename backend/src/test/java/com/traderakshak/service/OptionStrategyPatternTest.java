package com.traderakshak.service;

import com.traderakshak.service.OptionStrategyPattern.Leg;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class OptionStrategyPatternTest {

    private static String n(Leg... legs) { return OptionStrategyPattern.name(List.of(legs)); }
    private static Leg ce(double k) { return new Leg("CE", k); }
    private static Leg pe(double k) { return new Leg("PE", k); }

    @Test void singleLegs() { assertEquals("Single call", n(ce(100))); assertEquals("Single put", n(pe(100))); }
    @Test void straddleAndStrangle() { assertEquals("Straddle", n(ce(200), pe(200))); assertEquals("Strangle", n(ce(225), pe(170))); }
    @Test void spreads() { assertEquals("Call spread", n(ce(100), ce(110))); assertEquals("Put spread", n(pe(90), pe(100))); }
    @Test void butterflyAndLadder() { assertEquals("Call butterfly", n(ce(90), ce(100), ce(110))); assertEquals("Put ladder", n(pe(90), pe(100), pe(130))); }
    @Test void ironShapes() {
        assertEquals("Iron condor", n(pe(80), pe(90), ce(110), ce(120)));
        assertEquals("Iron butterfly", n(pe(90), pe(100), ce(100), ce(110)));
    }
    @Test void threeMixedLegs() {
        // The screenshot's ADANIENT: 2,400 CE, 2,500 CE and 2,500 PE.
        assertEquals("Straddle with extra call", n(ce(2400), ce(2500), pe(2500)));
        assertEquals("Call spread with a put (seagull)", n(ce(110), ce(120), pe(90)));
    }
    @Test void labelGroupsByStockAndExpiry() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(new HashMap<>(Map.of("stock", "ADANIPOWER", "expiry", "2027-02-23", "option_type", "PE", "strike", 200)));
        rows.add(new HashMap<>(Map.of("stock", "ADANIPOWER", "expiry", "2027-02-23", "option_type", "CE", "strike", 200)));
        rows.add(new HashMap<>(Map.of("stock", "AMBER", "expiry", "2027-02-23", "option_type", "CE", "strike", 7000)));
        OptionStrategyPattern.label(rows);
        assertEquals("Straddle", rows.get(0).get("strategy"));
        assertEquals(2, rows.get(1).get("legs"));
        assertEquals("Single call", rows.get(2).get("strategy"));
    }
}
