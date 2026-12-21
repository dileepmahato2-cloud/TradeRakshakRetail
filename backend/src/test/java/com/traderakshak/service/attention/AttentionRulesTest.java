package com.traderakshak.service.attention;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The three Attention Alert rules, on hand-written closes.
 *
 * <p>The list handed to a rule is already one close per TRADING session, so a holiday week is not a
 * separate case for the arithmetic - it is the same five places back over a longer stretch of the
 * calendar. {@code holidayWeek} says so explicitly, because it is the thing most likely to be got
 * wrong by someone changing this later.
 */
class AttentionRulesTest {

    private static List<Double> closes(double... v) {
        List<Double> out = new ArrayList<>();
        for (double d : v) out.add(d);
        return out;
    }

    // ── Rule 1: the week's return is above the threshold ─────────────────────

    @Test
    void weeklyReturnFlagsAMoveAboveTheThreshold() {
        // 100 five sessions ago, 103 now: +3%, above 2%.
        AttentionRules.Hit h = AttentionRules.weeklyReturn(closes(100, 101, 100, 102, 101, 103), 5, 2.0);
        assertNotNull(h);
        assertEquals(3.0, h.value(), 1e-9);
        assertEquals("+3.00% in 5 trading days", h.text());
    }

    @Test
    void weeklyReturnIsSilentExactlyAtTheThreshold() {
        // 102 on 100 is exactly 2%: the rule says ABOVE 2%, so this is not a finding.
        assertNull(AttentionRules.weeklyReturn(closes(100, 1, 1, 1, 1, 102), 5, 2.0));
        // A hair over is.
        assertNotNull(AttentionRules.weeklyReturn(closes(100, 1, 1, 1, 1, 102.01), 5, 2.0));
    }

    @Test
    void weeklyReturnRefusesAWindowItDoesNotHave() {
        // Five sessions back needs six closes. Five is not "nearly enough" - it is a different sum.
        assertNull(AttentionRules.weeklyReturn(closes(100, 101, 102, 103, 104), 5, 2.0));
    }

    @Test
    void holidayWeekChangesNothingBecauseTheListIsSessionsNotDays() {
        // Mon, Tue, (holiday Wed), Thu, Fri, Mon - six sessions spanning eight calendar days.
        // The caller skipped the holiday, so "5 trading days ago" is still five places back.
        List<Double> sessions = closes(200, 202, 204, 203, 206);
        assertNull(AttentionRules.weeklyReturn(sessions, 5, 2.0), "five closes cannot answer a five-session look-back");
        sessions.add(0, 198.0);
        AttentionRules.Hit h = AttentionRules.weeklyReturn(sessions, 5, 2.0);
        assertNotNull(h, "with the sixth session present the window exists");
        assertEquals((206.0 / 198.0 - 1) * 100, h.value(), 1e-9);
    }

    @Test
    void weeklyReturnIgnoresAZeroOrMissingClose() {
        assertNull(AttentionRules.weeklyReturn(closes(0, 1, 1, 1, 1, 103), 5, 2.0));
        assertNull(AttentionRules.weeklyReturn(null, 5, 2.0));
    }

    // ── Rule 2: the return is below the target ───────────────────────────────

    @Test
    void targetMissedUsesTheHoldingPriceWhenThereIsOne() {
        // Held from 100, now 106: +6%, below the 15% being watched for.
        AttentionRules.Hit h = AttentionRules.targetMissed(closes(104, 105, 106), 100.0, 22, 15.0);
        assertNotNull(h);
        assertEquals(6.0, h.value(), 1e-9);
        assertEquals("+6.00% over 22 trading days", h.text());
    }

    @Test
    void targetMissedFallsBackToTheRollingWindowWithoutAHolding() {
        List<Double> c = new ArrayList<>();
        for (int i = 0; i <= 22; i++) c.add(100.0 + i * 0.2);   // 23 closes: 100.0 .. 104.4
        AttentionRules.Hit h = AttentionRules.targetMissed(c, null, 22, 15.0);
        assertNotNull(h);
        assertEquals(4.4, h.value(), 1e-9);
    }

    @Test
    void targetMissedIsSilentWhenTheTargetIsReached() {
        assertNull(AttentionRules.targetMissed(closes(100, 120), 100.0, 22, 15.0));
        // Exactly on target is reached, not missed.
        assertNull(AttentionRules.targetMissed(closes(100, 115), 100.0, 22, 15.0));
        assertNotNull(AttentionRules.targetMissed(closes(100, 114.99), 100.0, 22, 15.0));
    }

    @Test
    void targetMissedRefusesARollingWindowItDoesNotHave() {
        assertNull(AttentionRules.targetMissed(closes(100, 101, 102), null, 22, 15.0),
            "a 22-session return must not be answered from three sessions");
    }

    @Test
    void aLossReadsWithAMinusSignNotAHyphen() {
        AttentionRules.Hit h = AttentionRules.targetMissed(closes(90.0), 100.0, 22, 15.0);
        assertNotNull(h);
        assertTrue(h.text().startsWith("\u2212"), "expected a true minus sign, got: " + h.text());
    }

    // ── Rule 3: a run of losses ──────────────────────────────────────────────

    @Test
    void downClosesNeedsTheRunToEndAtTheNewestClose() {
        // Four lower closes running up to the newest.
        assertNotNull(AttentionRules.downCloses(closes(110, 109, 108, 107, 106), 4));
        // The same four, but the newest session turned up: the run has ended and is not news today.
        assertNull(AttentionRules.downCloses(closes(110, 109, 108, 107, 106, 107), 4));
    }

    @Test
    void downClosesIsSilentOnAShorterRun() {
        assertNull(AttentionRules.downCloses(closes(110, 109, 110, 109, 108), 4));
        assertNull(AttentionRules.downCloses(closes(108, 107), 4), "two closes cannot show four lower ones");
    }

    @Test
    void anUnchangedCloseBreaksTheRun() {
        // Flat is not lower. Four "down or flat" closes are not four down closes.
        assertNull(AttentionRules.downCloses(closes(110, 109, 109, 108, 107), 4));
    }

    @Test
    void losingTradesWantsEveryOneOfTheLastFewToHaveLost() {
        assertNotNull(AttentionRules.losingTrades(Arrays.asList(-10.0, -20.0, -5.0, -1.0), 4));
        assertNull(AttentionRules.losingTrades(Arrays.asList(-10.0, -20.0, 3.0, -1.0), 4));
        assertNull(AttentionRules.losingTrades(Arrays.asList(-10.0, -20.0, -5.0), 4), "three trades cannot show four");
    }

    @Test
    void aTradeThatBrokeEvenIsNotALoss() {
        assertNull(AttentionRules.losingTrades(Arrays.asList(-10.0, 0.0, -5.0, -1.0), 4));
    }

    // ── The dispatcher ──────────────────────────────────────────────────────

    @Test
    void applySendsEachRuleToItsOwnArithmetic() {
        var weekly = java.util.Map.<String, Object>of("period_days", 5, "threshold_pct", 2.0);
        assertNotNull(AttentionRules.apply("WEEKLY_RETURN", weekly, closes(100, 1, 1, 1, 1, 105), null, null));

        var closesBasis = java.util.Map.<String, Object>of("loss_count", 3, "basis", "CLOSES");
        assertNotNull(AttentionRules.apply("CONSECUTIVE_LOSSES", closesBasis, closes(110, 109, 108, 107), null, null));

        var tradesBasis = java.util.Map.<String, Object>of("loss_count", 3, "basis", "TRADES");
        assertNull(AttentionRules.apply("CONSECUTIVE_LOSSES", tradesBasis, closes(110, 109, 108, 107), null, null),
            "the TRADES basis must not fall back to closes: it would report a different thing under the same name");
        assertNotNull(AttentionRules.apply("CONSECUTIVE_LOSSES", tradesBasis, null, null, Arrays.asList(-1.0, -2.0, -3.0)));
    }

    @Test
    void anUnknownRuleFindsNothingRatherThanGuessing() {
        assertNull(AttentionRules.apply("SOMETHING_ELSE", java.util.Map.of(), closes(1, 2, 3), null, null));
    }

    @Test
    void noFindingUsesAWordTheProductForbids() {
        // Rule 1 of the product: never buy, sell, long, short, target, stop-loss, entry, exit,
        // signal, bull or bear - anywhere a reader can see, and these texts go in the pop-up.
        List<String> texts = List.of(
            AttentionRules.weeklyReturn(closes(100, 1, 1, 1, 1, 105), 5, 2.0).text(),
            AttentionRules.targetMissed(closes(104), 100.0, 22, 15.0).text(),
            AttentionRules.downCloses(closes(110, 109, 108, 107, 106), 4).text(),
            AttentionRules.losingTrades(Arrays.asList(-1.0, -2.0, -3.0, -4.0), 4).text(),
            AttentionAlertService.ruleName("WEEKLY_RETURN"),
            AttentionAlertService.ruleName("RETURN_TARGET_MISSED"),
            AttentionAlertService.ruleName("CONSECUTIVE_LOSSES"));
        for (String t : texts) {
            String low = t.toLowerCase();
            for (String banned : List.of("buy", "sell", "long", "short", "target", "stop-loss", "stop loss",
                                         "entry", "exit", "signal", "bullish", "bearish")) {
                assertFalse(low.matches(".*\\b" + banned.replace(" ", "\\s") + "\\b.*"),
                    "\"" + t + "\" uses the forbidden word \"" + banned + "\"");
            }
        }
    }
}
