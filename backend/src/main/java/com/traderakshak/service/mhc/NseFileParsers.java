package com.traderakshak.service.mhc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Parsers for the NSE files of docs/03: security-wise delivery (sec_bhavdata_full), participant-wise open
 * interest and the F&O bhavcopy (UDiFF and legacy). Columns are found by header name, never position;
 * blank, "-" and "NA" become null and thousands separators are removed.
 */
public final class NseFileParsers {

    private NseFileParsers() {}

    // ── shared helpers ───────────────────────────────────────────────────────────────────────

    /** Splits one CSV line, honouring double quotes, and trims every field. */
    public static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') { q = !q; continue; }
            if (c == ',' && !q) { out.add(cur.toString().trim()); cur.setLength(0); continue; }
            cur.append(c);
        }
        out.add(cur.toString().trim());
        return out;
    }

    static String norm(String h) { return h == null ? "" : h.replace("\uFEFF", "").trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""); }

    static Map<String, Integer> header(List<String> h) {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i < h.size(); i++) m.putIfAbsent(norm(h.get(i)), i);
        return m;
    }

    static String text(List<String> f, Integer i) {
        if (i == null || i >= f.size()) return null;
        String v = f.get(i).trim();
        return v.isEmpty() || v.equals("-") || v.equalsIgnoreCase("NA") ? null : v;
    }

    public static Double num(List<String> f, Integer i) {
        String v = text(f, i);
        if (v == null) return null;
        try { return Double.parseDouble(v.replace(",", "")); } catch (NumberFormatException e) { return null; }
    }

    private static final DateTimeFormatter[] DATES = {
        DateTimeFormatter.ISO_LOCAL_DATE,
        new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd-MM-yyyy"),
        DateTimeFormatter.ofPattern("dd/MM/yyyy"),
        new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd MMM yyyy").toFormatter(Locale.ENGLISH),
    };

    /** A date in any of the formats NSE uses; null when none fits. */
    public static LocalDate date(String v) {
        if (v == null) return null;
        String s = v.trim();
        for (DateTimeFormatter f : DATES) { try { return LocalDate.parse(s, f); } catch (Exception ignored) {} }
        return null;
    }

    /** The first CSV inside a ZIP, or the bytes themselves when they are not a ZIP. */
    public static String unzipFirst(byte[] bytes) throws IOException {
        if (bytes.length > 1 && bytes[0] == 'P' && bytes[1] == 'K') {
            try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry e;
                while ((e = z.getNextEntry()) != null) if (!e.isDirectory()) return new String(z.readAllBytes(), StandardCharsets.UTF_8);
            }
            throw new IOException("The ZIP file is empty");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Refuses an HTML page served in place of a file (NSE answers some refusals with 200 and a page). */
    public static void requireNotHtml(String text) {
        String head = text.stripLeading().toLowerCase(Locale.ROOT);
        if (head.startsWith("<!doctype") || head.startsWith("<html")) throw new IllegalStateException("NSE returned a web page instead of the file");
    }

    // ── Security-wise delivery ───────────────────────────────────────────────────────────────

    public record DeliveryRow(String symbol, String series, LocalDate date, Double prevClose, Double open, Double high, Double low,
                              Double close, Double avgPrice, Double tradedQty, Double tradedValue, Long trades,
                              Double deliveryQty, Double deliveryPct) {}

    public static final List<String> DELIVERY_REQUIRED = List.of("SYMBOL", "SERIES", "DATE1", "CLOSE_PRICE", "DELIV_PER");

    /** Rows of sec_bhavdata_full. Throws when a required column is missing or a row's DATE1 is not `expected`. */
    public static List<DeliveryRow> delivery(String csv, LocalDate expected) {
        requireNotHtml(csv);
        String[] lines = csv.split("\r?\n");
        if (lines.length == 0) return List.of();
        Map<String, Integer> h = header(split(lines[0]));
        List<String> missing = DELIVERY_REQUIRED.stream().filter(c -> !h.containsKey(norm(c))).toList();
        if (!missing.isEmpty()) throw new IllegalArgumentException("Missing column(s): " + String.join(", ", missing));
        List<DeliveryRow> out = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> f = split(lines[i]);
            String sym = text(f, h.get("SYMBOL"));
            if (sym == null) continue;
            LocalDate d = date(text(f, h.get("DATE1")));
            if (expected != null && (d == null || !d.equals(expected)))
                throw new IllegalArgumentException("DATE1 " + text(f, h.get("DATE1")) + " does not match the file's date " + expected);
            Double lacs = num(f, h.get("TURNOVERLACS"));
            Double trades = num(f, h.get("NOOFTRADES"));
            out.add(new DeliveryRow(sym, text(f, h.get("SERIES")), d, num(f, h.get("PREVCLOSE")), num(f, h.get("OPENPRICE")),
                num(f, h.get("HIGHPRICE")), num(f, h.get("LOWPRICE")), num(f, h.get("CLOSEPRICE")), num(f, h.get("AVGPRICE")),
                num(f, h.get("TTLTRDQNTY")), lacs == null ? null : lacs * 100_000, trades == null ? null : trades.longValue(),
                num(f, h.get("DELIVQTY")), num(f, h.get("DELIVPER"))));
        }
        return out;
    }

    // ── Participant-wise open interest ───────────────────────────────────────────────────────

    public record ParticipantRow(String clientType, Long futIdxLong, Long futIdxShort, Long futStkLong, Long futStkShort,
                                 Long optIdxCallLong, Long optIdxPutLong, Long optIdxCallShort, Long optIdxPutShort,
                                 Long totalLong, Long totalShort) {}

    /** Skips the title line; starts at the row whose first cell is "Client Type". */
    public static List<ParticipantRow> participantOi(String csv) {
        requireNotHtml(csv);
        String[] lines = csv.split("\r?\n");
        int start = -1;
        for (int i = 0; i < lines.length; i++) if (norm(split(lines[i]).get(0)).equals("CLIENTTYPE")) { start = i; break; }
        if (start < 0) throw new IllegalArgumentException("No \"Client Type\" header row");
        Map<String, Integer> h = header(split(lines[start]));
        List<ParticipantRow> out = new ArrayList<>();
        for (int i = start + 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> f = split(lines[i]);
            String ct = text(f, 0);
            if (ct == null) continue;
            out.add(new ParticipantRow(ct, lng(f, h, "FUTUREINDEXLONG"), lng(f, h, "FUTUREINDEXSHORT"), lng(f, h, "FUTURESTOCKLONG"),
                lng(f, h, "FUTURESTOCKSHORT"), lng(f, h, "OPTIONINDEXCALLLONG"), lng(f, h, "OPTIONINDEXPUTLONG"),
                lng(f, h, "OPTIONINDEXCALLSHORT"), lng(f, h, "OPTIONINDEXPUTSHORT"), lng(f, h, "TOTALLONGCONTRACTS"), lng(f, h, "TOTALSHORTCONTRACTS")));
        }
        return out;
    }

    private static Long lng(List<String> f, Map<String, Integer> h, String col) {
        Double d = num(f, h.get(col)); return d == null ? null : d.longValue();
    }

    // ── F&O bhavcopy: Nifty 50 index options only ────────────────────────────────────────────

    public record OptionRow(LocalDate expiry, double strike, String type, Double close, Double settle, Double underlying, Double volume) {}

    /** NIFTY index options (OPTIDX / IDO) from a UDiFF or legacy F&O bhavcopy. */
    public static List<OptionRow> niftyOptions(String csv) {
        requireNotHtml(csv);
        String[] lines = csv.split("\r?\n");
        Map<String, Integer> h = header(split(lines[0]));
        boolean udiff = h.containsKey("TCKRSYMB");
        List<OptionRow> out = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> f = split(lines[i]);
            String sym = text(f, h.get(udiff ? "TCKRSYMB" : "SYMBOL"));
            String inst = text(f, h.get(udiff ? "FININSTRMTP" : "INSTRUMENT"));
            if (!"NIFTY".equals(sym) || inst == null || !(inst.equals("IDO") || inst.equals("OPTIDX"))) continue;
            String type = text(f, h.get(udiff ? "OPTNTP" : "OPTIONTYP"));
            Double strike = num(f, h.get(udiff ? "STRKPRIC" : "STRIKEPR"));
            LocalDate exp = date(text(f, h.get(udiff ? "XPRYDT" : "EXPIRYDT")));
            if (type == null || strike == null || exp == null) continue;
            Double vol = udiff ? num(f, h.get("TTLTRADGVOL")) : num(f, h.get("CONTRACTS"));
            out.add(new OptionRow(exp, strike, type.toUpperCase(Locale.ROOT), num(f, h.get(udiff ? "CLSPRIC" : "CLOSE")),
                num(f, h.get(udiff ? "STTLMPRIC" : "SETTLEPR")), udiff ? num(f, h.get("UNDRLYGPRIC")) : null, vol));
        }
        return out;
    }

    // ── Skew ─────────────────────────────────────────────────────────────────────────────────

    /** Black-Scholes price of a European option, no dividends. */
    public static double bs(boolean call, double s, double k, double t, double r, double sigma) {
        double d1 = (Math.log(s / k) + (r + sigma * sigma / 2) * t) / (sigma * Math.sqrt(t)), d2 = d1 - sigma * Math.sqrt(t);
        return call ? s * HealthScoreEngine.phi(d1) - k * Math.exp(-r * t) * HealthScoreEngine.phi(d2)
                    : k * Math.exp(-r * t) * HealthScoreEngine.phi(-d2) - s * HealthScoreEngine.phi(-d1);
    }

    /** Implied volatility (annual, as a fraction) by bisection; null when the price is outside the model's range. */
    public static Double impliedVol(boolean call, double price, double s, double k, double t, double r) {
        double lo = 1e-4, hi = 5.0;
        if (price <= 0 || t <= 0) return null;
        if (bs(call, s, k, t, r, lo) > price || bs(call, s, k, t, r, hi) < price) return null;
        for (int i = 0; i < 200; i++) {
            double mid = (lo + hi) / 2;
            if (bs(call, s, k, t, r, mid) > price) hi = mid; else lo = mid;
            if (hi - lo < 1e-9) break;
        }
        return (lo + hi) / 2;
    }

    public record Skew(double value, LocalDate expiry, double spot, double putStrike, double callStrike, double putIv, double callIv) {}

    /**
     * Near-month Nifty 50 put IV at spot - 5% minus call IV at spot + 5%, in IV points. The near month is
     * the first expiry at least `minDaysToExpiry` calendar days away, so the last days of a series (when
     * IVs are unstable) roll to the next one. Each strike is the listed one nearest its target that has a
     * price; IVs use the closing price (settlement price when there was no trade).
     */
    public static Skew skew(List<OptionRow> rows, LocalDate tradeDate, double spot, double rate, int minDaysToExpiry) {
        TreeSet<LocalDate> exps = new TreeSet<>();
        for (OptionRow o : rows) if (!o.expiry().isBefore(tradeDate.plusDays(minDaysToExpiry))) exps.add(o.expiry());
        if (exps.isEmpty()) return null;
        LocalDate exp = exps.first();
        double t = (exp.toEpochDay() - tradeDate.toEpochDay()) / 365.0;
        OptionRow put = nearest(rows, exp, "PE", spot * 0.95), call = nearest(rows, exp, "CE", spot * 1.05);
        if (put == null || call == null) return null;
        Double pIv = impliedVol(false, price(put), spot, put.strike(), t, rate);
        Double cIv = impliedVol(true, price(call), spot, call.strike(), t, rate);
        if (pIv == null || cIv == null) return null;
        return new Skew(100 * (pIv - cIv), exp, spot, put.strike(), call.strike(), 100 * pIv, 100 * cIv);
    }

    private static double price(OptionRow o) {
        return o.close() != null && o.close() > 0 && o.volume() != null && o.volume() > 0 ? o.close() : o.settle() != null ? o.settle() : 0;
    }

    private static OptionRow nearest(List<OptionRow> rows, LocalDate exp, String type, double target) {
        OptionRow best = null;
        for (OptionRow o : rows) {
            if (!o.expiry().equals(exp) || !o.type().equals(type) || price(o) <= 0) continue;
            if (best == null || Math.abs(o.strike() - target) < Math.abs(best.strike() - target)) best = o;
        }
        return best;
    }
}
