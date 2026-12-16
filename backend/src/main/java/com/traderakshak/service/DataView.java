package com.traderakshak.service;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * The data view of the request being served (design 15.4 "lagged view").
 *
 * <p>Opened by {@code DataViewInterceptor} for an INSTITUTE-scope request, from the signed-in account
 * on the server, never from a parameter or header. While it is open, the shared price reads
 * (StockTrackerService.executablePricePoints and resolveCurrentPricesBatch, JournalMarketService
 * currentPrices and closes) return the close on or before the cut-off instead of a live or newer
 * price. Nothing is open for platform scope or for jobs, which keep live access.
 *
 * <p>Bound to the request thread. Work handed to another thread does not carry it; such work must
 * not serve an institute screen.
 */
public final class DataView {

    /** One delayed price: the daily close and the session it belongs to. */
    public record Close(double price, String tradeDate) {}

    /**
     * @param cutoff the institute cut-off, from {@link DataLagService#cutoffFor}
     * @param source reads the last close on or before a date per symbol, keyed as given (upper case)
     */
    public record Lagged(DataLagService.Cutoff cutoff, BiFunction<Collection<String>, LocalDate, Map<String, Close>> source) {
        public LocalDate asOf() { return cutoff.asOf(); }
        public Map<String, Close> closes(Collection<String> symbols) { return source.apply(symbols, cutoff.cutOff()); }
    }

    private static final ThreadLocal<Lagged> CURRENT = new ThreadLocal<>();

    private DataView() {}

    public static Optional<Lagged> current() { return Optional.ofNullable(CURRENT.get()); }

    public static void open(Lagged lagged) { CURRENT.set(lagged); }

    public static void close() { CURRENT.remove(); }

    /** Runs work under a view and always closes it again (tests, and any caller outside a request). */
    public static <T> T within(Lagged lagged, Supplier<T> work) {
        Lagged before = CURRENT.get();
        CURRENT.set(lagged);
        try { return work.get(); }
        finally { if (before == null) CURRENT.remove(); else CURRENT.set(before); }
    }
}
