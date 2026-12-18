package com.traderakshak.service.chart;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The only place the Chart screen gets prices from. Today {@link DemoChartDataProvider} answers with
 * clearly labelled demo data; a licensed feed replaces it by implementing this interface and being
 * selected in {@link ChartService}. Nothing else in the chart code knows where prices come from.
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

    /**
     * Bars of {@code symbol} in {@code tf}, oldest first: at most {@code limit} bars that start before
     * {@code before}, built only from data that ended at or before {@code until}. The last bar may be
     * a period still in progress (a week, a day in session, an hour): {@link Page#lastPartial()} says so.
     *
     * @return null when the provider does not know the symbol
     */
    Page bars(String symbol, ChartTimeframe tf, LocalDateTime before, LocalDateTime until, int limit);

    record ChartSymbol(String symbol, String name, String exchange) {}

    record ChartBar(LocalDateTime start, double open, double high, double low, double close, long volume) {}

    /**
     * @param hasMore     older bars exist before the first one returned
     * @param lastPartial the last bar's period has not ended yet
     */
    record Page(List<ChartBar> bars, boolean hasMore, boolean lastPartial) {}
}
