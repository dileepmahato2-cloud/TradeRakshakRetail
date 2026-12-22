package com.traderakshak.service.mcap;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The calculation, the checks against NSE's own figures, and the ranking. Pure: no database, so every rule
 * is unit-tested on its own.
 *
 * <ul>
 *   <li>The close is NSE's official close from its prices file (the PR zip's pd file, or sec_bhavdata_full).
 *       That is the close NSE's own market cap uses; the close printed in the market-cap file is not
 *       (on 4 Dec 2026 it differed for 831 of 3,252 rows). A security that did not trade that day takes its
 *       close from our released day for its last trade date; failing that, the printed close, and a
 *       difference from NSE is a warning (W403), because NSE's earlier close is in neither file.</li>
 *   <li>Market cap (Rs) = close x issued shares; shown in crore (/ 1,00,00,000), rounded only for display.</li>
 *   <li>One figure per company (ISIN). Series are never added together; when a company appears in two
 *       series the first in the allowed list is kept.</li>
 *   <li>Ranks use the unrounded six-month average: 1-100 Large, 101-250 Mid, the rest Small.</li>
 * </ul>
 */
public final class McapRules {

    private McapRules() {}

    public static final BigDecimal CRORE = new BigDecimal("10000000");
    static final MathContext MC = MathContext.DECIMAL128;

    /** A stored day of one company. */
    public record Record(String isin, String symbol, String series, BigDecimal close, LocalDate lastTradeDate,
                         BigDecimal issuedShares, BigDecimal faceValue, BigDecimal publishedRs,
                         BigDecimal bhavClose, BigDecimal diffPct) {
        public BigDecimal mcapRs() { return close.multiply(issuedShares); }
    }

    /** A check's result. {@code passed=false} with an E3xx code blocks the release. */
    public record Issue(String code, String isin, String symbol, BigDecimal ours, BigDecimal published,
                        BigDecimal diffPct, boolean passed, String message) {}

    public record Day(LocalDate tradeDate, List<Record> records, List<Issue> issues, int rowsInFile,
                      int inScope, int sourceFailures, BigDecimal coveragePct, BigDecimal maxDiffPct) {}

    /**
     * Turns NSE's file into stored records and checks.
     *
     * @param isinBySymbol NSE symbol to ISIN (from stock_master)
     * @param bhav         NSE's official close for securities that traded; may be null
     * @param previousRs   the previous released day's market cap per ISIN, for the one-day-move review
     */
    public static Day build(McapFiles.McapFile file, Map<String, String> isinBySymbol, McapFiles.BhavFile bhav,
                            List<String> allowedSeries, BigDecimal tolerancePct, BigDecimal dailyMovePct,
                            Map<String, BigDecimal> previousRs) {
        return build(file, isinBySymbol, bhav, allowedSeries, tolerancePct, dailyMovePct, previousRs, null);
    }

    /** As above; {@code earlierClose(isin, lastTradeDate)} gives our released close for a security that did not trade. */
    public static Day build(McapFiles.McapFile file, Map<String, String> isinBySymbol, McapFiles.BhavFile bhav,
                            List<String> allowedSeries, BigDecimal tolerancePct, BigDecimal dailyMovePct,
                            Map<String, BigDecimal> previousRs,
                            java.util.function.BiFunction<String, LocalDate, BigDecimal> earlierClose) {
        java.util.Set<String> notTraded = new java.util.HashSet<>();
        List<Issue> issues = new ArrayList<>();
        Map<String, Record> byIsin = new LinkedHashMap<>();
        Map<String, Integer> seriesRank = new HashMap<>();
        for (int i = 0; i < allowedSeries.size(); i++) seriesRank.put(allowedSeries.get(i).trim().toUpperCase(Locale.ROOT), i);
        int inScope = 0, failures = 0;
        BigDecimal maxDiff = BigDecimal.ZERO;

        for (McapFiles.McapRow r : file.rows()) {
            if (!seriesRank.containsKey(r.series())) continue;
            if (r.category() != null && r.category().toLowerCase(Locale.ROOT).contains("permitted")) continue;
            inScope++;
            if (pos(r.issueSize()) == null || pos(r.close()) == null || pos(r.marketCapRs()) == null) {
                issues.add(new Issue("E201", null, r.symbol(), null, r.marketCapRs(), null, false,
                    "Line " + r.line() + ": price, issue size or NSE's market cap is missing or zero; left out."));
                continue;
            }
            String isin = isinBySymbol.get(r.symbol());
            if (isin == null) {
                issues.add(new Issue("E202", null, r.symbol(), null, r.marketCapRs(), null, false,
                    "Line " + r.line() + ": " + r.symbol() + " is not in the NSE stock master, so it has no ISIN; left out."));
                continue;
            }
            Record existing = byIsin.get(isin);
            if (existing != null) {
                boolean keepNew = seriesRank.get(r.series()) < seriesRank.get(existing.series());
                issues.add(new Issue("I502", isin, r.symbol(), null, null, null, true,
                    r.symbol() + " appears in " + existing.series() + " and " + r.series() + "; kept "
                        + (keepNew ? r.series() : existing.series()) + " (series are never added together)."));
                if (!keepNew) continue;
            }
            BigDecimal official = null;
            if (bhav != null) {
                McapFiles.BhavRow b = bhav.bySymbolSeries().get(r.symbol() + "|" + r.series());
                if (b != null && pos(b.close()) != null) official = b.close();
            }
            BigDecimal close = official;
            if (close == null && earlierClose != null && r.lastTradeDate() != null && r.lastTradeDate().isBefore(file.tradeDate()))
                close = pos(earlierClose.apply(isin, r.lastTradeDate()));
            if (close == null) {
                close = r.close();
                if (bhav != null) notTraded.add(isin);   // no official close today and none of ours to fall back on
            }
            BigDecimal ours = close.multiply(r.issueSize());
            BigDecimal diff = ours.divide(r.marketCapRs(), MC).subtract(BigDecimal.ONE).abs().multiply(BigDecimal.valueOf(100));
            if (!notTraded.contains(isin) && diff.compareTo(maxDiff) > 0) maxDiff = diff;
            byIsin.put(isin, new Record(isin, r.symbol(), r.series(), close, r.lastTradeDate(), r.issueSize(),
                r.faceValue(), r.marketCapRs(), official, diff));
        }

        for (Record rec : byIsin.values()) {
            if (rec.diffPct().compareTo(tolerancePct) > 0 && notTraded.contains(rec.isin())) {
                issues.add(new Issue("W403", rec.isin(), rec.symbol(), rec.mcapRs(), rec.publishedRs(), rec.diffPct(), true,
                    rec.symbol() + " did not trade on " + file.tradeDate() + " (last trade " + rec.lastTradeDate() + "); NSE's figure uses an earlier close"
                        + " that neither file gives, so ours (printed close " + rec.close().toPlainString() + ") differs by "
                        + rec.diffPct().setScale(4, RoundingMode.HALF_UP).toPlainString() + "%. Loading that earlier day fixes it."));
            } else if (rec.diffPct().compareTo(tolerancePct) > 0) {
                failures++;
                issues.add(new Issue("E301", rec.isin(), rec.symbol(), rec.mcapRs(), rec.publishedRs(), rec.diffPct(), false,
                    rec.symbol() + ": close x issue size differs from NSE's market cap by " + rec.diffPct().setScale(6, RoundingMode.HALF_UP).toPlainString()
                        + "% (limit " + tolerancePct.toPlainString() + "%)."));
            }
            BigDecimal prev = previousRs == null ? null : previousRs.get(rec.isin());
            if (prev != null && prev.signum() > 0) {
                BigDecimal move = pct(rec.mcapRs(), prev);
                if (move.compareTo(dailyMovePct) > 0)
                    issues.add(new Issue("W401", rec.isin(), rec.symbol(), rec.mcapRs(), prev, move, true,
                        rec.symbol() + ": market cap moved " + move.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + "% in a day; check for a split or bonus."));
            }
        }

        BigDecimal coverage = inScope == 0 ? BigDecimal.ZERO
            : BigDecimal.valueOf(byIsin.size()).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(inScope), 3, RoundingMode.HALF_DOWN);
        return new Day(file.tradeDate(), new ArrayList<>(byIsin.values()), issues, file.rows().size(), inScope, failures, coverage, maxDiff);
    }

    // ---------------------------------------------------------------- ranking

    public record Average(String isin, String symbol, String company, BigDecimal avgCr, int days, String basis) {}

    public record Ranked(Average avg, int rank, String category) {}

    /** Ranks by the unrounded average, largest first; ties go to the lower ISIN so a re-run ranks the same. */
    public static List<Ranked> rank(List<Average> in) {
        List<Average> s = new ArrayList<>(in);
        s.sort(Comparator.comparing(Average::avgCr).reversed().thenComparing(Average::isin));
        List<Ranked> out = new ArrayList<>(s.size());
        for (int i = 0; i < s.size(); i++) out.add(new Ranked(s.get(i), i + 1, category(i + 1)));
        return out;
    }

    public static String category(int rank) {
        return rank <= 100 ? "LARGE" : rank <= 250 ? "MID" : "SMALL";
    }

    /** Six-month period start: 1 January or 1 July of the date's half-year. */
    public static LocalDate periodStart(LocalDate d) {
        return LocalDate.of(d.getYear(), d.getMonthValue() <= 6 ? 1 : 7, 1);
    }

    public static BigDecimal crore(BigDecimal rs) { return rs.divide(CRORE, MC); }

    // ---------------------------------------------------------------- helpers

    private static BigDecimal pos(BigDecimal v) { return v != null && v.signum() > 0 ? v : null; }

    /**
     * Whether a changed row count stops the run. NSE's file also carries bonds and other securities: on
     * 17 Aug 2026 it grew 5.34% for good while the companies hardly changed. So a longer file passes when the
     * company count is steady; a shorter one always stops, as it may be cut off.
     */
    static boolean rowCountStops(int rowsBefore, int rowsNow, int companiesBefore, int companiesNow, BigDecimal limitPct) {
        if (rowsBefore == 0 || pct(BigDecimal.valueOf(rowsNow), BigDecimal.valueOf(rowsBefore)).compareTo(limitPct) <= 0) return false;
        return rowsNow < rowsBefore || companiesBefore == 0
            || pct(BigDecimal.valueOf(companiesNow), BigDecimal.valueOf(companiesBefore)).compareTo(limitPct) > 0;
    }

    static BigDecimal pct(BigDecimal a, BigDecimal b) {
        return a.divide(b, MC).subtract(BigDecimal.ONE).abs().multiply(BigDecimal.valueOf(100));
    }
}
