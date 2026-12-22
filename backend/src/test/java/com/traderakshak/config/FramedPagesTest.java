package com.traderakshak.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FramedPagesTest {

    static final String CSP = AppProperties.Security.DEFAULT_CSP;

    @Test
    void onlyTheBacktestScreenMayBeFramedAndOnlyBySameSite() {
        assertTrue(FramedPages.isFramed("/assets/fno-short-backtest/index.html"));
        assertTrue(FramedPages.policy("/assets/fno-short-backtest/index.html", CSP).contains("frame-ancestors 'self'"));
        assertFalse(FramedPages.policy("/assets/fno-short-backtest/index.html", CSP).contains("frame-ancestors 'none'"));
    }

    @Test
    void everyOtherPageStillRefusesFraming() {
        for (String uri : new String[] {"/", "/index.html", "/login", "/futures-options", "/api/fno/short-backtest/runs",
                                        "/assets/strategy-builder/index.html", "/assets/fno-short-backtest/../x.html", null}) {
            assertFalse(FramedPages.isFramed(uri), String.valueOf(uri));
            if (uri != null) assertEquals(CSP, FramedPages.policy(uri, CSP));
        }
    }
}
