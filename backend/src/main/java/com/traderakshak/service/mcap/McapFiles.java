package com.traderakshak.service.mcap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads NSE's daily files. Pure functions: no database, no network, so every rule here is unit-tested.
 *
 * <p>Headers are matched as the spec says: case, spaces and any text in brackets or after a slash are
 * removed, so "Close Price/Paid up value(Rs.)" is {@code closeprice} and "Market Cap(Rs.)" is
 * {@code marketcap}. A file whose header lacks a required column is refused whole (E102) rather than
 * read with a guessed column.
 */
public final class McapFiles {

    private McapFiles() {}

    /** A file that cannot be used, with the spec's error code. */
    public static final class FileError extends RuntimeException {
        public final String code;
        public FileError(String code, String message) { super(message); this.code = code; }
    }

    /** One line of NSE's market-cap file. Any number may be null when the file left it blank. */
    public record McapRow(int line, String symbol, String series, String name, String category,
                          LocalDate lastTradeDate, BigDecimal faceValue, BigDecimal issueSize,
                          BigDecimal close, BigDecimal marketCapRs) {}

    /** NSE's market-cap file for one day. */
    public record McapFile(LocalDate tradeDate, List<McapRow> rows) {}

    /** One line of sec_bhavdata_full: the independent close. */
    public record BhavRow(String symbol, String series, BigDecimal close) {}

    public record BhavFile(LocalDate tradeDate, Map<String, BhavRow> bySymbolSeries) {}

    static final String[] MCAP_REQUIRED = {"tradedate", "symbol", "series", "issuesize", "closeprice", "marketcap"};

    // ---------------------------------------------------------------- file kinds

    public enum Kind { PR_ZIP, MCAP_CSV, BHAV_CSV, UNKNOWN }

    private static final Pattern PR_NAME = Pattern.compile("(?i)^PR(\\d{2})(\\d{2})(\\d{2})\\.zip$");
    private static final Pattern MCAP_NAME = Pattern.compile("(?i)^MCAP_?(\\d{2})(\\d{2})(\\d{4})\\.csv$");
    private static final Pattern BHAV_NAME = Pattern.compile("(?i)^sec_bhavdata_full_(\\d{2})(\\d{2})(\\d{4})\\.csv$");

    public static Kind kindOf(String fileName) {
        String n = baseName(fileName);
        if (PR_NAME.matcher(n).matches()) return Kind.PR_ZIP;
        if (MCAP_NAME.matcher(n).matches()) return Kind.MCAP_CSV;
        if (BHAV_NAME.matcher(n).matches()) return Kind.BHAV_CSV;
        return Kind.UNKNOWN;
    }

    /** The date a file's name claims, or null. Checked against the date inside the file. */
    public static LocalDate dateFromName(String fileName) {
        String n = baseName(fileName);
        Matcher m;
        if ((m = PR_NAME.matcher(n)).matches())
            return safeDate(2000 + Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
        if ((m = MCAP_NAME.matcher(n)).matches() || (m = BHAV_NAME.matcher(n)).matches())
            return safeDate(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
        return null;
    }

    public static String prName(LocalDate d) { return "PR" + d.format(DateTimeFormatter.ofPattern("ddMMyy")) + ".zip"; }
    public static String mcapName(LocalDate d) { return "MCAP" + d.format(DateTimeFormatter.ofPattern("ddMMyyyy")) + ".csv"; }
    public static String bhavName(LocalDate d) { return "sec_bhavdata_full_" + d.format(DateTimeFormatter.ofPattern("ddMMyyyy")) + ".csv"; }

    // ---------------------------------------------------------------- the PR zip

    /** The market-cap CSV inside NSE's PRddmmyy.zip. E102 when the zip has none. */
    public static byte[] mcapFromPrZip(byte[] zip) {
        byte[] b = entryFromPrZip(zip, "mcap");
        if (b == null) throw new FileError("E102", "The zip has no MCAPddmmyyyy.csv inside it.");
        return b;
    }

    /**
     * The prices file (pdddmmyyyy.csv) inside the PR zip: NSE's official close for every security that traded.
     * NSE's own market cap is this close x issue size (checked on 4 Dec 2026: all 3,099 traded rows agree to
     * 0.0000002%), whereas the close printed in the market-cap file can differ. Null when the zip has none.
     */
    public static byte[] pricesFromPrZip(byte[] zip) {
        return entryFromPrZip(zip, "pd");
    }

    private static byte[] entryFromPrZip(byte[] zip, String prefix) {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                String n = baseName(e.getName());
                String low = n.toLowerCase(Locale.ROOT);
                if (!e.isDirectory() && low.startsWith(prefix) && low.substring(prefix.length()).matches("_?\\d{6,8}\\.csv")) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    in.transferTo(out);
                    return out.toByteArray();
                }
            }
        } catch (IOException ex) {
            throw new FileError("E102", "The zip could not be opened: " + ex.getMessage());
        }
        return null;
    }

    // ---------------------------------------------------------------- the market-cap file

    /**
     * Reads NSE's market-cap file. Refuses it (E101) when the trade date inside is not {@code expected}
     * (pass null to accept the file's own date), or (E102) when a required column is missing.
     */
    public static McapFile parseMcap(byte[] bytes, LocalDate expected) {
        List<List<String>> rows = csv(bytes);
        if (rows.isEmpty()) throw new FileError("E102", "The market-cap file is empty.");
        Map<String, Integer> col = header(rows.get(0));
        for (String need : MCAP_REQUIRED)
            if (!col.containsKey(need))
                throw new FileError("E102", "The market-cap file has no '" + need + "' column. Header: " + String.join(",", rows.get(0)));
        LocalDate fileDate = null;
        List<McapRow> out = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(String::isBlank)) continue;
            LocalDate d = date(cell(r, col.get("tradedate")));
            if (d == null) throw new FileError("E101", "Line " + (i + 1) + " has no readable trade date: '" + cell(r, col.get("tradedate")) + "'.");
            if (fileDate == null) fileDate = d;
            else if (!fileDate.equals(d))
                throw new FileError("E101", "The file mixes trade dates: " + fileDate + " and " + d + " (line " + (i + 1) + ").");
            out.add(new McapRow(i + 1,
                cell(r, col.get("symbol")).toUpperCase(Locale.ROOT),
                cell(r, col.get("series")).toUpperCase(Locale.ROOT),
                cell(r, col.get("securityname")),
                cell(r, col.get("category")),
                date(cell(r, col.get("lasttradedate"))),
                number(cell(r, col.get("facevalue"))),
                number(cell(r, col.get("issuesize"))),
                number(cell(r, col.get("closeprice"))),
                number(cell(r, col.get("marketcap")))));
        }
        if (fileDate == null) throw new FileError("E102", "The market-cap file has a header but no companies.");
        if (expected != null && !expected.equals(fileDate))
            throw new FileError("E101", "The file is for " + fileDate + ", not " + expected + ".");
        return new McapFile(fileDate, out);
    }

    // ---------------------------------------------------------------- sec_bhavdata_full

    /**
     * Reads the official close from sec_bhavdata_full (has a DATE1 column) or from the PR zip's pd file (no date
     * column: it takes {@code expected}, the zip's own trade date). Index rows (no series) are skipped.
     */
    public static BhavFile parseBhav(byte[] bytes, LocalDate expected) {
        List<List<String>> rows = csv(bytes);
        if (rows.isEmpty()) throw new FileError("E102", "The price file is empty.");
        Map<String, Integer> col = header(rows.get(0));
        boolean dated = col.containsKey("date1");
        if (!dated && expected == null) throw new FileError("E102", "The price file has no date; it is read only with its PR zip.");
        for (String need : new String[]{"symbol", "series", "closeprice"})
            if (!col.containsKey(need))
                throw new FileError("E102", "The price file has no '" + need + "' column.");
        LocalDate fileDate = null;
        Map<String, BhavRow> out = new HashMap<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(String::isBlank)) continue;
            LocalDate d = dated ? date(cell(r, col.get("date1"))) : expected;
            if (d == null) continue;
            String sym = cell(r, col.get("symbol")).toUpperCase(Locale.ROOT), ser = cell(r, col.get("series")).toUpperCase(Locale.ROOT);
            if (sym.isBlank() || ser.isBlank()) continue;
            if (fileDate == null) fileDate = d;
            out.put(sym + "|" + ser, new BhavRow(sym, ser, number(cell(r, col.get("closeprice")))));
        }
        if (fileDate == null) throw new FileError("E102", "The price file has no dated rows.");
        if (expected != null && !expected.equals(fileDate))
            throw new FileError("E101", "The price file is for " + fileDate + ", not " + expected + ".");
        return new BhavFile(fileDate, out);
    }

    // ---------------------------------------------------------------- helpers

    /** "Close Price/Paid up value(Rs.)" -> "closeprice". */
    static String normalise(String h) {
        String s = h == null ? "" : h.replace("\uFEFF", "");
        s = s.replaceAll("\\([^)]*\\)", "").replaceAll("\\[[^]]*]", "");
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    static Map<String, Integer> header(List<String> h) {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i < h.size(); i++) m.putIfAbsent(normalise(h.get(i)), i);
        return m;
    }

    private static final DateTimeFormatter[] DATES = {
        fmt("d MMM uuuu"), fmt("d-MMM-uuuu"), fmt("dd-MM-uuuu"), fmt("uuuu-MM-dd"), fmt("dd/MM/uuuu"), fmt("d-MMM-uu")
    };

    private static DateTimeFormatter fmt(String p) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p).toFormatter(Locale.ENGLISH);
    }

    static LocalDate date(String s) {
        if (s == null || s.isBlank() || s.equals("-")) return null;
        String t = s.trim();
        for (DateTimeFormatter f : DATES) {
            try { return LocalDate.parse(t, f); } catch (Exception ignore) { }
        }
        return null;
    }

    static BigDecimal number(String s) {
        if (s == null) return null;
        String t = s.replace(",", "").trim();
        if (t.isEmpty() || t.equals("-")) return null;
        try { return new BigDecimal(t); } catch (NumberFormatException e) { return null; }
    }

    private static String cell(List<String> r, Integer i) {
        return i == null || i >= r.size() || r.get(i) == null ? "" : r.get(i).trim();
    }

    /** RFC-4180 CSV: quoted fields, doubled quotes, CRLF or LF. */
    static List<List<String>> csv(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.UTF_8);
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder f = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '"') { f.append('"'); i++; } else q = false;
                } else f.append(c);
            } else if (c == '"') q = true;
            else if (c == ',') { row.add(f.toString()); f.setLength(0); }
            else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
                row.add(f.toString()); f.setLength(0);
                out.add(row); row = new ArrayList<>();
            } else f.append(c);
        }
        if (f.length() > 0 || !row.isEmpty()) { row.add(f.toString()); out.add(row); }
        return out;
    }

    static String baseName(String n) {
        if (n == null) return "";
        int i = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        return n.substring(i + 1).trim();
    }

    private static LocalDate safeDate(int y, int m, int d) {
        try { return LocalDate.of(y, m, d); } catch (Exception e) { return null; }
    }
}
