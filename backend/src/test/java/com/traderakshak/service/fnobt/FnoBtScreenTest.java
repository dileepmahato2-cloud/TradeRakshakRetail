package com.traderakshak.service.fnobt;

import com.traderakshak.service.FnoVolumeSellService;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The study's screening against the live scan's, at the defaults.
 *
 * <p>This is the test that matters most in phase 2. The study generalises the live scan's three
 * fixed comparisons into configurable ones, and the whole point of generalising rather than copying
 * is that at the default settings the answer must be identical. If these two ever disagree, the
 * screen a reader studies is not the screen they watch, and every result is about a different
 * strategy from the one they think they tested.
 */
class FnoBtScreenTest {

    private static FnoBtBars.Bar bar(LocalDate d, double close, double volume) {
        return new FnoBtBars.Bar(d, null, close, close, close, close, volume);
    }

    /** The study's view: bars oldest first, judging the last one. */
    private static List<FnoBtBars.Bar> series(double[] closes, double[] volumes) {
        List<FnoBtBars.Bar> bars = new ArrayList<>();
        LocalDate d = LocalDate.parse("2026-01-01");
        for (int i = 0; i < closes.length; i++) bars.add(bar(d.plusDays(i), closes[i], volumes[i]));
        return bars;
    }

    /** The live scan's view of the same series: [close, volume] of past sessions, NEWEST first. */
    private static List<double[]> pastNewestFirst(double[] closes, double[] volumes) {
        List<double[]> out = new ArrayList<>();
        for (int i = closes.length - 2; i >= 0; i--) out.add(new double[] { closes[i], volumes[i] });
        return out;
    }

    @Test
    void agreesWithTheLiveScanOnRandomSeries() {
        Random rnd = new Random(20261221L);
        int agreed = 0, qualified = 0;
        for (int trial = 0; trial < 500; trial++) {
            int n = 22;                                  // 20 past sessions + previous + judged
            double[] closes = new double[n];
            double[] volumes = new double[n];
            for (int i = 0; i < n; i++) {
                closes[i]  = 100 + rnd.nextInt(40) - 20;
                volumes[i] = 100_000 + rnd.nextInt(900_000);
            }
            var cfg = FnoBtConfig.withDefaults();
            var mine = FnoBtScreen.judge(series(closes, volumes), n - 1, cfg);
            var theirs = FnoVolumeSellService.evaluate("TEST", null,
                closes[n - 1], volumes[n - 1], pastNewestFirst(closes, volumes), "2026-01-22T15:30:00");

            assertNotNull(mine, "the study could not judge a complete 22-session series");
            assertEquals(theirs != null, mine.qualified(),
                "study and live scan disagreed on trial " + trial);
            if (mine.qualified()) {
                qualified++;
                assertEquals(theirs.avgVolume20(), mine.avgVolume(), 1.0, "average volume differs");
                assertEquals(theirs.prevClose(), mine.prevClose(), 0.001, "previous close differs");
            }
            agreed++;
        }
        assertEquals(500, agreed);
        assertTrue(qualified > 20, "the sample produced too few qualifying cases to be meaningful: " + qualified);
    }

    @Test
    void refusesAWindowWithAMissingSessionRatherThanAveragingOverIt() {
        double[] closes = new double[22], volumes = new double[22];
        java.util.Arrays.fill(closes, 100);
        java.util.Arrays.fill(volumes, 500_000);
        volumes[5] = 0;                                   // a hole inside the averaging window
        closes[21] = 90; volumes[21] = 900_000;
        assertNull(FnoBtScreen.judge(series(closes, volumes), 21, FnoBtConfig.withDefaults()));
    }

    @Test
    void tooLittleHistoryIsRefusedNotGuessed() {
        double[] closes = new double[10], volumes = new double[10];
        java.util.Arrays.fill(closes, 100);
        java.util.Arrays.fill(volumes, 500_000);
        assertNull(FnoBtScreen.judge(series(closes, volumes), 9, FnoBtConfig.withDefaults()));
    }

    @Test
    void operatorsAreConfigurableAndChangeTheAnswer() {
        double[] closes = new double[22], volumes = new double[22];
        java.util.Arrays.fill(closes, 100);
        java.util.Arrays.fill(volumes, 500_000);
        closes[21] = 110;                                 // a HIGHER close than yesterday
        volumes[21] = 900_000;
        var bars = series(closes, volumes);

        assertFalse(FnoBtScreen.judge(bars, 21, FnoBtConfig.withDefaults()).qualified(),
            "the default asks for a lower close, and this one is higher");
        assertTrue(FnoBtScreen.judge(bars, 21,
            FnoBtConfig.withDefaults().put("screen.priceVsRefOp", "GT")).qualified(),
            "flipped to greater-than, the same session qualifies");
    }

    @Test
    void everyConditionSwitchedOffScreensNothingIn() {
        double[] closes = new double[22], volumes = new double[22];
        java.util.Arrays.fill(closes, 100);
        java.util.Arrays.fill(volumes, 500_000);
        closes[21] = 90; volumes[21] = 900_000;
        var cfg = FnoBtConfig.withDefaults()
            .put("screen.volVsAvgEnabled", "false")
            .put("screen.volVsPrevEnabled", "false")
            .put("screen.priceVsRefEnabled", "false");
        assertFalse(FnoBtScreen.judge(series(closes, volumes), 21, cfg).qualified(),
            "no screening means nothing qualifies, not that everything does");
    }

    @Test
    void anyOfLetsOneConditionCarryTheSession() {
        double[] closes = new double[22], volumes = new double[22];
        java.util.Arrays.fill(closes, 100);
        java.util.Arrays.fill(volumes, 500_000);
        closes[21] = 110;                                 // fails the price condition
        volumes[21] = 900_000;                            // passes both volume conditions
        var bars = series(closes, volumes);
        assertFalse(FnoBtScreen.judge(bars, 21, FnoBtConfig.withDefaults()).qualified());
        assertTrue(FnoBtScreen.judge(bars, 21,
            FnoBtConfig.withDefaults().put("screen.anyOf", "true")).qualified());
    }

    @Test
    void aLongerLookbackChangesTheAverageItCompares() {
        double[] closes = new double[60], volumes = new double[60];
        java.util.Arrays.fill(closes, 100);
        for (int i = 0; i < 60; i++) volumes[i] = i < 40 ? 100_000 : 800_000;
        closes[59] = 90; volumes[59] = 820_000;
        var bars = series(closes, volumes);
        // Over 20 sessions the average is recent and high; over 50 it includes the quiet stretch.
        double avg20 = FnoBtScreen.judge(bars, 59, FnoBtConfig.withDefaults()).avgVolume();
        double avg50 = FnoBtScreen.judge(bars, 59,
            FnoBtConfig.withDefaults().put("screen.avgVolumePeriod", "50")).avgVolume();
        assertTrue(avg50 < avg20, "a longer look-back should pull the average down here");
    }
}
