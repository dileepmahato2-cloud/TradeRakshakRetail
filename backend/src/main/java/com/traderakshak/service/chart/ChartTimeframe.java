package com.traderakshak.service.chart;

import java.util.Arrays;

/** The chart's timeframes. Intraday ones are built from 1-minute bars, D/W/M from daily bars. */
public enum ChartTimeframe {
    M1("1m", 1), M5("5m", 5), M15("15m", 15), H1("1H", 60), D1("1D", 0), W1("1W", 0), MN1("1M", 0);

    public final String code;
    /** Minutes per bar for intraday timeframes, 0 for D/W/M. */
    public final int minutes;

    ChartTimeframe(String code, int minutes) { this.code = code; this.minutes = minutes; }

    public boolean intraday() { return minutes > 0; }

    public static ChartTimeframe of(String code) {
        if (code == null) throw new IllegalArgumentException("Choose a timeframe.");
        return Arrays.stream(values()).filter(t -> t.code.equals(code.trim())).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown timeframe \"" + code + "\". Use 1m, 5m, 15m, 1H, 1D, 1W or 1M."));
    }
}
