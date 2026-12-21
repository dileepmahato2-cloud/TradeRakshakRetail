package com.traderakshak.service.fnobt;

import com.traderakshak.service.scanner.ScanIndicators;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** The study reads the shared formula and nothing else, and refuses to judge a warm-up bar. */
class FnoBtIndicatorTest {

    private static List<FnoBtBars.Bar> bars(int n, long seed) {
        Random rnd = new Random(seed);
        List<FnoBtBars.Bar> out = new ArrayList<>();
        LocalDate d = LocalDate.parse("2025-04-01");
        double px = 500;
        for (int i = 0; i < n; i++) {
            px = Math.max(10, px + rnd.nextGaussian() * 5);
            out.add(new FnoBtBars.Bar(d.plusDays(i), null, px, px + 2, px - 2, px, 100_000 + rnd.nextInt(50_000)));
        }
        return out;
    }

    @Test
    void valuesAreTheSharedFormulasOwn() {
        var b = bars(300, 7L);
        var cfg = FnoBtConfig.withDefaults();
        var s = FnoBtIndicator.of(b, cfg, 100);
        double[][] direct = ScanIndicators.stochasticRsi(FnoBtBars.closes(b), 14, 28, 3, 3);
        for (int i = 0; i < b.size(); i++) {
            assertEquals(direct[0][i], s.k(i), 1e-12, "%K differs from the shared formula at " + i);
            assertEquals(direct[1][i], s.d(i), 1e-12, "%D differs from the shared formula at " + i);
        }
    }

    @Test
    void warmUpBarsAreNotJudgeable() {
        var s = FnoBtIndicator.of(bars(300, 11L), FnoBtConfig.withDefaults(), 100);
        assertFalse(s.usable(0));
        assertFalse(s.usable(99), "the hundredth bar is still warm-up at the daily minimum");
        assertTrue(s.usable(150), "well past warm-up, the series must be usable");
    }

    @Test
    void longerPeriodsPushTheFirstUsableBarOut() {
        var b = bars(400, 13L);
        int atDefault = FnoBtIndicator.of(b, FnoBtConfig.withDefaults(), 100).firstUsableIndex();
        int atLong = FnoBtIndicator.of(b, FnoBtConfig.withDefaults()
            .put("ind.rsiPeriod", "50").put("ind.stochPeriod", "100"), 100).firstUsableIndex();
        assertTrue(atLong > atDefault,
            "a reader who lengthens the periods must wait longer before a rule can be judged");
    }

    @Test
    void tooFewBarsIsRefusedBeforeAnyArithmetic() {
        assertFalse(FnoBtIndicator.enoughBars(bars(40, 3L), FnoBtConfig.withDefaults(), 100));
        assertTrue(FnoBtIndicator.enoughBars(bars(300, 3L), FnoBtConfig.withDefaults(), 100));
    }
}
