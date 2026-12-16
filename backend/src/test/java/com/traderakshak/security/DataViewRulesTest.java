package com.traderakshak.security;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * access/institute-data.txt against access/endpoints.txt: every address the institute roles reach by
 * default has a line (so the 30-day rule is a decision for each screen, not an accident), and every line
 * names a real address.
 */
class DataViewRulesTest {

    /** Modules V82, V84 and V86 grant INSTITUTE, FACILITATOR and STUDENT by default. */
    private static final Set<String> INSTITUTE_MODULES = Set.of("dashboard", "trading", "journal", "pnl", "events",
        "reports", "profile", "issues", "feedback", "facilitators", "students", "mapping", "my_students", "login_activity");

    private final EndpointRules endpoints = new EndpointRules();
    private final InstituteDataRules data = new InstituteDataRules();

    private static boolean instituteReaches(EndpointRules.Rule r) {
        if (r.needs().isEmpty()) return true;   // public or any login
        return r.needs().stream().allMatch(any -> any.stream()
            .anyMatch(p -> INSTITUTE_MODULES.contains(p.substring(0, p.indexOf('.') < 0 ? p.length() : p.indexOf('.')))));
    }

    @Test
    void everyAddressInstitutesReachIsDecided() {
        List<String> missing = new ArrayList<>();
        for (EndpointRules.Rule r : endpoints.all()) {
            if (!instituteReaches(r)) continue;
            boolean listed = data.all().stream().anyMatch(e -> e.method().equals(r.method()) && e.pattern().equals(r.pattern()));
            if (!listed) missing.add(r.method() + " " + r.pattern());
        }
        assertTrue(missing.isEmpty(), "Add these to " + InstituteDataRules.FILE + " as none or lagged <screen>: " + missing);
    }

    @Test
    void everyLineNamesARealAddress() {
        for (InstituteDataRules.Entry e : data.all()) {
            String method = e.method().equals("*") ? "GET" : e.method();
            assertTrue(endpoints.find(method, e.pattern()).isPresent(), e.method() + " " + e.pattern() + " is not in endpoints.txt");
        }
    }

    @Test
    void screensThatShowPricesAreOnTheView() {
        // The price screens institute logins have by default: each must read through the view and be logged.
        for (String[] a : new String[][]{
                {"GET", "/api/trading/dashboard"}, {"POST", "/api/trading/order/preview"}, {"POST", "/api/trading/order/submit"},
                {"GET", "/api/trading/pnl/dashboard"}, {"GET", "/api/trading/positions/open"}, {"POST", "/api/trading/positions/sweep"},
                {"GET", "/api/trading/journal"}, {"GET", "/api/journal/v2"}, {"GET", "/api/journal/v2/open"},
                {"GET", "/api/journal/v2/equity-curve"}}) {
            var e = data.find(a[0], a[1]).orElseThrow(() -> new AssertionError(a[1] + " not listed"));
            assertTrue(e.lagged(), a[1] + " shows prices and must be 'lagged'");
        }
    }

    @Test
    void malformedLinesAreRefused() {
        assertThrows(IllegalStateException.class, () -> InstituteDataRules.parse("GET /api/x"));
        assertThrows(IllegalStateException.class, () -> InstituteDataRules.parse("GET /api/x live"));
        assertThrows(IllegalStateException.class, () -> InstituteDataRules.parse("GET /api/x lagged"));
        assertEquals("s", InstituteDataRules.parse("GET /api/x lagged s").get(0).screen());
    }
}
