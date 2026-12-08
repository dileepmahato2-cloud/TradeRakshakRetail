package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * How a session's volume is derived from a cumulative feed.
 *
 * <p>Dhan reports total traded volume for the day so far, not the volume of each tick. Two
 * different figures can be taken from that, and the platform needs both:
 *
 * <ul>
 *   <li>a single bar's volume - the DIFFERENCE between two consecutive readings;</li>
 *   <li>the session's volume - simply the LAST reading of the day.</li>
 * </ul>
 *
 * <p>The daily fold used to sum the differences. These tests pin down why that is wrong: a
 * difference needs a previous reading to subtract from, so the first reading after the socket
 * connects contributes nothing, and everything traded before that moment vanishes. The live feed
 * is known to connect late - the service's own log records a reconnect at 09:50:31, 35 minutes
 * into the session - so this is the normal case, not an edge one.
 *
 * <p>Measured on 2026-11-29: all 1,651 bars the live aggregator had ever written held zero
 * volume, so the question had never actually been exercised against real data.
 */
class LiveVolumeCumulativeTest {

    /** A bar's own volume: the growth in the day's total while the bar was open. */
    private static double barDelta(Double previousReading, double reading) {
        if (reading <= 0) return 0;
        if (previousReading == null || reading < previousReading) return 0;
        return reading - previousReading;
    }

    /**
     * The daily fold's rule: a cumulative reading written by the live feed wins; otherwise the
     * per-bar figures have to be summed, which is what the broker's own intraday bars hold.
     */
    private static Double sessionVolume(Double liveCumulativeMax, Double perBarSum) {
        Double chosen = (liveCumulativeMax != null && liveCumulativeMax != 0)
            ? liveCumulativeMax : perBarSum;
        return (chosen == null || chosen == 0) ? null : chosen;
    }

    @Test
    @DisplayName("a late connect loses turnover from the deltas but not from the last reading")
    void lateConnectLosesDeltasOnly() {
        // The feed connects at 09:50 with 400,000 shares already traded, then sees two more
        // readings. The true session volume is the final reading: 520,000.
        double first = 400_000, second = 480_000, third = 520_000;

        double deltaSum = barDelta(null, first)          // nothing to subtract from -> 0
                        + barDelta(first, second)        // 80,000
                        + barDelta(second, third);       // 40,000
        assertEquals(120_000, deltaSum, 0.001, "the deltas can only describe what they witnessed");

        assertEquals(520_000, third, 0.001, "the last reading already contains the whole day");
        assertEquals(400_000, third - deltaSum, 0.001,
            "exactly the pre-connect turnover is what summing deltas drops");
    }

    @Test
    @DisplayName("with no missed open the two agree")
    void completeSessionAgrees() {
        // Connected from the first print, so the first reading IS the first trade.
        double r1 = 0, r2 = 90_000, r3 = 150_000;
        double deltaSum = barDelta(null, r1) + barDelta(r1, r2) + barDelta(r2, r3);
        assertEquals(150_000, deltaSum, 0.001);
        assertEquals(r3, deltaSum, 0.001, "nothing to recover when nothing was missed");
    }

    @Test
    @DisplayName("a re-sent or stale reading never lowers the day's total")
    void cumulativeNeverGoesBackwards() {
        double stored = 480_000;
        double resent = 300_000;          // an older packet arriving late
        assertEquals(480_000, Math.max(stored, resent), 0.001);
        // And it must not produce a negative bar volume either.
        assertEquals(0, barDelta(stored, resent), 0.001);
    }

    @Test
    @DisplayName("the live cumulative figure is preferred over a sum of per-bar figures")
    void cumulativePreferredOverSum() {
        // The same session seen both ways: the live rows know the day reached 520,000, while
        // summing their deltas would claim 120,000.
        assertEquals(520_000.0, sessionVolume(520_000.0, 120_000.0));
    }

    @Test
    @DisplayName("broker-fetched intraday bars still have to be summed")
    void brokerBarsAreSummed() {
        // Those rows carry a per-bar figure in total_volume and no cumulative reading at all,
        // so there is nothing to prefer and the sum is the only correct answer.
        assertEquals(150_000.0, sessionVolume(null, 150_000.0));
    }

    @Test
    @DisplayName("legacy live rows storing a zero fall through to the sum rather than winning")
    void zeroCumulativeDoesNotShadowTheSum() {
        // The 1,651 bars written before the feed parsed volume hold 0. A plain COALESCE would
        // pick that 0 and report no volume for a session that has some.
        assertEquals(150_000.0, sessionVolume(0.0, 150_000.0));
    }

    @Test
    @DisplayName("a session with genuinely no volume reports absent, not zero")
    void noVolumeIsNull() {
        // A zero here means "not measured", and a screen testing volume against an average must
        // be able to tell that from a real zero. Never report an unmeasured figure as a number.
        assertNull(sessionVolume(0.0, 0.0));
        assertNull(sessionVolume(null, null));
    }
}
