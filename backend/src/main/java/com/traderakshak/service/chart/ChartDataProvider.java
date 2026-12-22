package com.traderakshak.service.chart;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The only place the Chart screen gets prices from. {@link StoredChartDataProvider} answers from the stored
 * broker candles; {@link DemoChartDataProvider} (generated prices) is kept only as a test fixture. A licensed
 * feed would implement this interface and be selected in {@link ChartService}. Nothing else in the chart code
 * knows where prices come from.
 *
 * <p>All times are Indian wall-clock times (IST). A bar is identified by its start time.
 */
public interface ChartDataProvider {

    /** Short id, stored with nothing; shown in the API meta. */
    String id();

    /** What the screen shows as the data source, e.g. "Demo data (not real prices)". */
    String label();

    /** True when the prices are not real market prices. */
    boolean demo();

    List<ChartSymbol> symbols();

    /** One symbol by its exact code (case ignored); empty when the provider does not know it. */
    default Optional<ChartSymbol> find(String symbol) {
        String key = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        return symbols().stream().filter(s -> s.symbol().equals(key)).findFirst();
    }

    /** The last {@code n} daily bars closed or in progress by {@code until}, oldest first (the watchlist quote). */
    default List<ChartBar> recentDays(String symbol, LocalDateTime until, int n) {
        Page p = bars(symbol, ChartTimeframe.D1, until.plusDays(1), until, n);
        return p == null ? List.of() : p.bars();
    }

    /**
     * Bars of {@code symbol} in {@code tf}, oldest first: at most {@code limit} bars that start before
     * {@code before}, built only from data that ended at or before {@code until}. The last bar may be
     * a period still in progress (a week, a day in session, an hour): {@link Page#lastPartial()} says so.
     *
     * @return null when the provider does not know the symbol
     */
    Page bars(String symbol, ChartTimeframe tf, LocalDateTime before, LocalDateTime until, int limit);

    /**
     * The stored candles of one width as they are, for the Scanner: {@code code} is 1D or an N-minute / N-hour width
     * (5m, 1h). At most {@code limit} of the latest bars by {@code until}, oldest first; the last may be in progress.
     * This default reads the widths the chart knows; a provider with other stored widths overrides it.
     *
     * @return null when the symbol or that width is not available
     */
    default Page storedBars(String symbol, String code, LocalDateTime until, int limit) {
        ChartTimeframe tf = switch (code == null ? "" : code) {
            case "1m" -> ChartTimeframe.M1;
            case "5m" -> ChartTimeframe.M5;
            case "15m" -> ChartTimeframe.M15;
            case "1h" -> ChartTimeframe.H1;
            case "1D" -> ChartTimeframe.D1;
            default -> null;
        };
        return tf == null ? null : bars(symbol, tf, until.plusDays(1), until, limit);
    }

    record ChartSymbol(String symbol, String name, String exchange) {}

    record ChartBar(LocalDateTime start, double open, double high, double low, double close, long volume) {}

    /**
     * @param hasMore     older bars exist before the first one returned
     * @param lastPartial the last bar's period has not ended yet
     */
    record Page(List<ChartBar> bars, boolean hasMore, boolean lastPartial) {}
}
