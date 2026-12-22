package com.traderakshak.service.rules;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * AMFI's market-cap list: every listed company ranked by its six-month average market cap, with SEBI's
 * grouping (ranks 1-100 Large cap, 101-250 Mid cap, the rest Small cap). AMFI publishes it twice a year as
 * an Excel file; an administrator uploads that file here and the newest upload is the list in force.
 *
 * <p>Nothing is guessed. A stock that is not in the list has no group ({@code null}), and when no list has
 * been uploaded the Strategy Builder says "Not loaded" rather than inventing one. A stock is matched by its
 * ISIN (every NSE row of stock_master has one), or by AMFI's NSE symbol when the ISIN is not found.
 */
@Service
@RequiredArgsConstructor
public class AmfiMarketCapService {

    public static final String LARGE = "Large cap", MID = "Mid cap", SMALL = "Small cap";
    /** AMFI's own file is about 5,000 companies; a much longer file is not that list. */
    static final int MAX_ROWS = 20_000;

    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    /** One company of the file. {@code category} is LARGE, MID or SMALL. */
    public record Entry(Integer rank, String company, String isin, String nseSymbol, BigDecimal avgMcapCr, String category) {}

    /** What a file held: its companies, and whether the group had to be taken from the rank. */
    public record Parsed(List<Entry> entries, boolean categoryDerived) {}

    // ── Reading the file ─────────────────────────────────────────────────────

    /**
     * Reads AMFI's file (xlsx, xls or csv). The header row is found by its words, wherever it is (AMFI's file
     * has title rows above it): it must name the ISIN, and either the categorisation or the rank (Sr. No.).
     * Rows without a valid ISIN are skipped (AMFI's file ends with notes). Refused, with the reason, when the
     * file is not that list.
     */
    public static Parsed parse(byte[] bytes, String fileName) {
        List<List<String>> rows = fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".csv") ? csvRows(bytes) : sheetRows(bytes);
        int head = -1;
        Map<String, Integer> col = Map.of();
        for (int i = 0; i < Math.min(rows.size(), 30) && head < 0; i++) {
            Map<String, Integer> c = columns(rows.get(i));
            if (c.containsKey("isin") && (c.containsKey("category") || c.containsKey("rank"))) { head = i; col = c; }
        }
        if (head < 0)
            throw new IllegalArgumentException("This is not AMFI's market-cap file: no header row names the ISIN and the categorisation (or Sr. No.).");
        boolean derived = !col.containsKey("category");
        List<Entry> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = head + 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            String isin = cell(r, col.get("isin")).toUpperCase(Locale.ROOT);
            if (!isin.matches("IN[A-Z0-9]{9}[0-9]")) continue;
            if (!seen.add(isin)) throw new IllegalArgumentException("The ISIN " + isin + " appears twice in the file (row " + (i + 1) + ").");
            Integer rank = integer(cell(r, col.get("rank")));
            String category = derived ? fromRank(rank) : category(cell(r, col.get("category")));
            if (category == null)
                throw new IllegalArgumentException("Row " + (i + 1) + " (" + isin + ") has no " + (derived ? "rank" : "Large / Mid / Small cap group") + ".");
            String nse = cell(r, col.get("nse")).toUpperCase(Locale.ROOT);
            out.add(new Entry(rank, blankToNull(cell(r, col.get("company"))), isin, nse.isEmpty() ? null : nse, decimal(cell(r, col.get("mcap"))), category));
            if (out.size() > MAX_ROWS) throw new IllegalArgumentException("The file has more than " + MAX_ROWS + " companies; AMFI's list has about 5,000.");
        }
        if (out.isEmpty()) throw new IllegalArgumentException("The file has a header row but no company rows with an ISIN.");
        long large = out.stream().filter(e -> "LARGE".equals(e.category())).count();
        if (large == 0 || large > 150)
            throw new IllegalArgumentException("The file lists " + large + " Large cap companies; AMFI's list has 100. Check that this is the right file.");
        return new Parsed(out, derived);
    }

    /** Which column holds what, by the words of AMFI's header (case and spacing ignored). */
    static Map<String, Integer> columns(List<String> header) {
        Map<String, Integer> c = new HashMap<>();
        for (int k = 0; k < header.size(); k++) {
            String h = header.get(k).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
            if (h.isEmpty()) continue;
            if (h.equals("isin") || h.startsWith("isin ")) c.putIfAbsent("isin", k);
            else if (h.startsWith("sr") || h.equals("rank") || h.startsWith("rank ")) c.putIfAbsent("rank", k);
            else if (h.contains("categor")) c.putIfAbsent("category", k);
            else if (h.contains("company")) c.putIfAbsent("company", k);
            else if (h.equals("nse symbol") || (h.contains("nse") && h.contains("symbol"))) c.putIfAbsent("nse", k);
            else if (h.contains("average of all")) c.putIfAbsent("mcap", k);
        }
        return c;
    }

    /** "Large Cap" / "Mid Cap" / "Small Cap" (any case or spacing) to LARGE / MID / SMALL; anything else is null. */
    static String category(String text) {
        String t = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        if (t.startsWith("large")) return "LARGE";
        if (t.startsWith("mid")) return "MID";
        if (t.startsWith("small")) return "SMALL";
        return null;
    }

    /** SEBI's rule (circular of 6 Oct 2017): ranks 1-100 Large, 101-250 Mid, 251 on Small. */
    static String fromRank(Integer rank) {
        if (rank == null || rank < 1) return null;
        return rank <= 100 ? "LARGE" : rank <= 250 ? "MID" : "SMALL";
    }

    public static String label(String category) {
        return category == null ? null : switch (category) { case "LARGE" -> LARGE; case "MID" -> MID; case "SMALL" -> SMALL; default -> null; };
    }

    private static List<List<String>> sheetRows(byte[] bytes) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sh = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            // AMFI's file computes "Sr. No." as RANK(J) and "Average of All Exchanges" as AVERAGE(E,G,I), and the
            // June 2026 file was saved without those results for many rows. Reading only the saved value gave
            // blank ranks and averages, so AMFI's own formulas are evaluated here.
            org.apache.poi.ss.usermodel.FormulaEvaluator eval = wb.getCreationHelper().createFormulaEvaluator();
            List<List<String>> out = new ArrayList<>();
            for (Row row : sh) {
                List<String> r = new ArrayList<>();
                for (int k = 0; k < Math.max(0, row.getLastCellNum()); k++) {
                    Cell c = row.getCell(k);
                    r.add(c == null ? "" : formatted(fmt, eval, c));
                }
                out.add(r);
                if (out.size() > MAX_ROWS + 100) break;
            }
            return out;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("The file could not be read as an Excel workbook. Upload AMFI's .xlsx file, or save it as .csv.");
        }
    }

    /** The cell's value, evaluating a formula whose result the file did not save; blank when it cannot be worked out. */
    private static String formatted(DataFormatter fmt, org.apache.poi.ss.usermodel.FormulaEvaluator eval, Cell c) {
        try {
            return fmt.formatCellValue(c, eval).trim();
        } catch (RuntimeException e) {
            return c.getCellType() == org.apache.poi.ss.usermodel.CellType.FORMULA ? "" : fmt.formatCellValue(c).trim();
        }
    }

    private static List<List<String>> csvRows(byte[] bytes) {
        List<List<String>> out = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null && out.size() <= MAX_ROWS + 100) out.add(csvLine(line.replace("\uFEFF", "")));
        } catch (Exception e) {
            throw new IllegalArgumentException("The CSV file could not be read.");
        }
        return out;
    }

    /** One CSV line, with "quoted, fields" and "" inside quotes. */
    static List<String> csvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (q) {
                if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { b.append('"'); i++; }
                else if (ch == '"') q = false;
                else b.append(ch);
            } else if (ch == '"') q = true;
            else if (ch == ',') { out.add(b.toString().trim()); b.setLength(0); }
            else b.append(ch);
        }
        out.add(b.toString().trim());
        return out;
    }

    private static String cell(List<String> r, Integer k) { return k == null || k >= r.size() || r.get(k) == null ? "" : r.get(k).trim(); }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : (s.length() > 300 ? s.substring(0, 300) : s); }
    private static Integer integer(String s) {
        String t = s.replaceAll("[,\\s]", "");
        if (t.matches("\\d+(\\.0+)?")) return (int) Double.parseDouble(t);
        return null;
    }
    private static BigDecimal decimal(String s) {
        String t = s.replaceAll("[,\\s]", "");
        try { return t.isEmpty() ? null : new BigDecimal(t).setScale(2, java.math.RoundingMode.HALF_UP); } catch (NumberFormatException e) { return null; }
    }

    // ── Storing and reading ──────────────────────────────────────────────────

    /** Stores a new list; it is the one in force from now on. Audited. */
    @Transactional
    public Map<String, Object> upload(User u, byte[] bytes, String fileName, String asOnText) {
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("Choose AMFI's market-cap file to upload.");
        if (bytes.length > 10 * 1024 * 1024) throw new IllegalArgumentException("The file is larger than 10 MB; AMFI's file is far smaller.");
        LocalDate asOn;
        try { asOn = LocalDate.parse(String.valueOf(asOnText).trim()); }
        catch (Exception e) { throw new IllegalArgumentException("Give the date AMFI's list is as on (for example 2026-06-30)."); }
        if (asOn.isAfter(DateUtil.todayDate())) throw new IllegalArgumentException("The list's date cannot be in the future.");
        Parsed p = parse(bytes, fileName);
        String name = fileName == null ? null : fileName.replaceAll("[^A-Za-z0-9 ._()-]", "_");
        if (name != null && name.length() > 200) name = name.substring(0, 200);
        Long listId = jdbc.queryForObject("INSERT INTO amfi_mcap_list (as_on, file_name, rows_count, category_derived, uploaded_by) VALUES (?, ?, ?, ?, ?) RETURNING id",
            Long.class, asOn, name, p.entries().size(), p.categoryDerived(), u.getId());
        jdbc.batchUpdate("INSERT INTO amfi_mcap (list_id, rank, company_name, isin, nse_symbol, avg_mcap_cr, category) VALUES (?, ?, ?, ?, ?, ?, ?)",
            p.entries(), 1000, (ps, e) -> {
                ps.setLong(1, listId);
                if (e.rank() == null) ps.setNull(2, java.sql.Types.INTEGER); else ps.setInt(2, e.rank());
                ps.setString(3, e.company());
                ps.setString(4, e.isin());
                ps.setString(5, e.nseSymbol());
                ps.setBigDecimal(6, e.avgMcapCr());
                ps.setString(7, e.category());
            });
        audit.record(u, "AMFI_MCAP_UPLOAD", "amfi_mcap_list", listId, name, null,
            Map.of("as_on", asOn.toString(), "rows", p.entries().size(), "category_derived", p.categoryDerived()));
        return status();
    }

    /** The list in force: its date, size, when and from which file it came, and how many NSE stocks it matches. */
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> l = jdbc.queryForList("SELECT id, as_on, file_name, rows_count, category_derived, "
            + "to_char(uploaded_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS uploaded_at FROM amfi_mcap_list ORDER BY id DESC LIMIT 1");
        if (l.isEmpty()) {
            out.put("loaded", false);
            out.put("message", "No AMFI market-cap list has been uploaded. The Strategy Builder shows \"Not loaded\" in the Market cap column until one is.");
            return out;
        }
        Map<String, Object> cur = l.get(0);
        long id = ((Number) cur.get("id")).longValue();
        out.put("loaded", true);
        out.put("as_on", String.valueOf(cur.get("as_on")));
        out.put("as_on_label", LocalDate.parse(String.valueOf(cur.get("as_on"))).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)));
        out.put("file_name", cur.get("file_name"));
        out.put("rows", cur.get("rows_count"));
        out.put("category_derived", cur.get("category_derived"));
        out.put("uploaded_at", cur.get("uploaded_at"));
        out.put("counts", jdbc.queryForList("SELECT category, COUNT(*) AS n FROM amfi_mcap WHERE list_id = ? GROUP BY category ORDER BY category", id));
        Integer matched = jdbc.queryForObject("SELECT COUNT(DISTINCT m.isin) FROM amfi_mcap m JOIN stock_master s ON s.exchange = 'NSE' AND s.isin = m.isin WHERE m.list_id = ?", Integer.class, id);
        out.put("matched_nse", matched);
        return out;
    }

    /** The list in force, or null when none has been uploaded. */
    public LocalDate asOn() {
        List<LocalDate> l = jdbc.query("SELECT as_on FROM amfi_mcap_list ORDER BY id DESC LIMIT 1", (r, i) -> r.getDate(1).toLocalDate());
        return l.isEmpty() ? null : l.get(0);
    }

    /**
     * Each symbol's group in the list in force ("Large cap", "Mid cap", "Small cap"). A symbol not in the list
     * is left out of the map. Empty when no list has been uploaded: the caller says "Not loaded".
     */
    public Map<String, String> categories(Collection<String> symbols) {
        Map<String, String> out = new HashMap<>();
        if (symbols == null || symbols.isEmpty()) return out;
        String[] syms = symbols.toArray(String[]::new);
        jdbc.query("WITH cur AS (SELECT id FROM amfi_mcap_list ORDER BY id DESC LIMIT 1) "
                + "SELECT s.symbol, m.category FROM unnest(?::text[]) AS s(symbol) "
                + "LEFT JOIN stock_master sm ON sm.exchange = 'NSE' AND sm.symbol = s.symbol "
                + "JOIN cur ON TRUE "
                + "JOIN amfi_mcap m ON m.list_id = cur.id AND (m.isin = sm.isin OR (sm.isin IS NULL AND m.nse_symbol = s.symbol))",
            rs -> { out.putIfAbsent(rs.getString(1), label(rs.getString(2))); }, (Object) syms);
        // AMFI's NSE symbol, for a stock whose ISIN changed or is missing from stock_master.
        List<String> rest = Arrays.stream(syms).filter(s -> !out.containsKey(s)).toList();
        if (!rest.isEmpty())
            jdbc.query("WITH cur AS (SELECT id FROM amfi_mcap_list ORDER BY id DESC LIMIT 1) "
                    + "SELECT m.nse_symbol, m.category FROM amfi_mcap m JOIN cur ON m.list_id = cur.id WHERE m.nse_symbol = ANY(?::text[])",
                rs -> { out.putIfAbsent(rs.getString(1), label(rs.getString(2))); }, (Object) rest.toArray(String[]::new));
        return out;
    }
}
