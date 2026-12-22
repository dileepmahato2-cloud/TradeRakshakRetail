package com.traderakshak.service.mhc;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Admin uploads on Market Data Upload & Backfill: NSE delivery files (CSV or ZIP), and the NSE industry
 * classification. Each upload writes one upload_logs row.
 */
@Service
public class MarketUploadService {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final MarketDataLoader loader;

    public MarketUploadService(JdbcTemplate jdbc, PlatformTransactionManager tm, MarketDataLoader loader) {
        this.jdbc = jdbc; this.tx = new TransactionTemplate(tm); this.loader = loader;
    }

    /** One or more sec_bhavdata_full files; a ZIP may hold several. The day comes from DATE1. */
    public List<Map<String, Object>> delivery(String fileName, byte[] bytes, long userId) throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, String> files = new LinkedHashMap<>();
        if (bytes.length > 1 && bytes[0] == 'P' && bytes[1] == 'K') {
            try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry e;
                while ((e = z.getNextEntry()) != null) if (!e.isDirectory()) files.put(e.getName(), new String(z.readAllBytes(), StandardCharsets.UTF_8));
            }
        } else files.put(fileName, new String(bytes, StandardCharsets.UTF_8));
        for (var f : files.entrySet()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("file", f.getKey());
            try {
                List<NseFileParsers.DeliveryRow> rows = NseFileParsers.delivery(f.getValue(), null);
                Set<LocalDate> dates = new TreeSet<>();
                rows.forEach(x -> { if (x.date() != null) dates.add(x.date()); });
                if (dates.size() != 1) throw new IllegalArgumentException(dates.isEmpty() ? "No DATE1 in the file" : "The file mixes several dates: " + dates);
                LocalDate d = dates.iterator().next();
                int n = loader.storeDelivery(rows, d);
                r.put("trade_date", d.toString()); r.put("rows_loaded", n); r.put("rows_rejected", rows.size() - n); r.put("status", "LOADED");
                log(userId, f.getKey(), "DELIVERY", "COMPLETED", rows.size(), n, null);
            } catch (Exception e) {
                r.put("status", "REJECTED"); r.put("message", e.getMessage());
                log(userId, f.getKey(), "DELIVERY", "FAILED", 0, 0, e.getMessage());
            }
            out.add(r);
        }
        return out;
    }

    /**
     * The NSE industry classification: Symbol and Industry are required; ISIN, Company name, Macro sector,
     * Sector and Basic industry are kept when present. A row replaces the same stock's row of the same
     * effective date; every other stock stays, so a short file of additions never wipes the full list. Returns the rows loaded and the traded symbols still without an Industry.
     */
    public Map<String, Object> classification(String fileName, byte[] bytes, LocalDate effectiveFrom, long userId) throws Exception {
        String csv = (IndustryWorkbook.isExcel(bytes) ? IndustryWorkbook.toCsv(bytes) : NseFileParsers.unzipFirst(bytes)).replace("\uFEFF", "");
        NseFileParsers.requireNotHtml(csv);
        String[] lines = csv.split("\r?\n");
        Map<String, Integer> h = NseFileParsers.header(NseFileParsers.split(lines[0]));
        Integer cSym = pick(h, "SYMBOL", "NSESYMBOL", "SYMBOLNAME"), cInd = pick(h, "INDUSTRY");
        if (cSym == null || cInd == null) throw new IllegalArgumentException("The file needs the columns Symbol and Industry");
        Integer cIsin = pick(h, "ISIN", "ISINCODE"), cCo = pick(h, "COMPANYNAME", "COMPANY", "NAMEOFCOMPANY"),
                cMacro = pick(h, "MACROECONOMICSECTOR", "MACROSECTOR", "MACROECONOMICINDICATOR"), cSec = pick(h, "SECTOR"),
                cBasic = pick(h, "BASICINDUSTRY");
        List<Object[]> rows = new ArrayList<>();
        int rejected = 0;
        // NSE's detailed file names finer industries and says so with its other tiers. Any other file must use
        // NSE's own group names: another site's names would split every sector and overwrite the right ones.
        boolean detailed = cMacro != null || cBasic != null;
        Set<String> notNse = new LinkedHashSet<>();
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> f = NseFileParsers.split(lines[i]);
            String sym = NseFileParsers.text(f, cSym), ind = NseFileParsers.text(f, cInd);
            if (sym == null || ind == null || !seen.add(sym.toUpperCase(Locale.ROOT))) { rejected++; continue; }
            if (!detailed) {
                String nse = IndustryWorkbook.nseName(ind);
                if (nse == null) { notNse.add(ind); continue; }
                ind = nse;
            }
            rows.add(new Object[]{sym.toUpperCase(Locale.ROOT), effectiveFrom, NseFileParsers.text(f, cIsin), NseFileParsers.text(f, cCo),
                NseFileParsers.text(f, cMacro), NseFileParsers.text(f, cSec), ind, NseFileParsers.text(f, cBasic), userId});
        }
        if (!notNse.isEmpty()) {
            String why = "Nothing was saved. These are not NSE industry names: " + String.join(", ", notNse.stream().limit(5).toList())
                + (notNse.size() > 5 ? " and " + (notNse.size() - 5) + " more" : "") + ". Download the Excel format to see the names to use.";
            log(userId, fileName, "INDUSTRY_CLASSIFICATION", "FAILED", 0, 0, why);
            throw new IllegalArgumentException(why);
        }
        if (rows.isEmpty()) throw new IllegalArgumentException("No row has both a Symbol and an Industry");
        tx.executeWithoutResult(s -> {
            jdbc.batchUpdate("INSERT INTO industry_classification(symbol,effective_from,isin,company_name,macro_sector,sector,industry,basic_industry,uploaded_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT (symbol,effective_from) DO UPDATE SET isin=EXCLUDED.isin, company_name=EXCLUDED.company_name, "
                + "macro_sector=EXCLUDED.macro_sector, sector=EXCLUDED.sector, industry=EXCLUDED.industry, basic_industry=EXCLUDED.basic_industry, uploaded_by=EXCLUDED.uploaded_by", rows);
        });
        log(userId, fileName, "INDUSTRY_CLASSIFICATION", "COMPLETED", rows.size() + rejected, rows.size(), null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows_loaded", rows.size()); out.put("rows_rejected", rejected); out.put("effective_from", effectiveFrom.toString());
        out.put("industries", jdbc.queryForObject("SELECT count(DISTINCT industry) FROM industry_classification WHERE effective_from=?", Integer.class, effectiveFrom));
        out.put("unclassified_traded", jdbc.queryForList("SELECT b.symbol FROM broker_delivery_volumes b WHERE b.broker_name='nse' AND b.series='EQ' "
            + "AND b.trade_date=(SELECT max(trade_date) FROM broker_delivery_volumes WHERE broker_name='nse') "
            + "AND NOT EXISTS (SELECT 1 FROM industry_classification c WHERE c.symbol=upper(b.symbol)) ORDER BY b.traded_value DESC NULLS LAST LIMIT 200", String.class));
        return out;
    }

    /** The Excel format to fill in, listing the companies of the latest session that have no industry, most traded first. */
    public byte[] classificationFormat() throws Exception {
        return IndustryWorkbook.format(jdbc.queryForList("SELECT b.symbol, max(m.isin) AS isin, max(m.company_name) AS name FROM broker_delivery_volumes b "
            + "LEFT JOIN stock_master m ON m.exchange='NSE' AND m.symbol=b.symbol "
            + "WHERE b.broker_name='nse' AND b.series IN ('EQ','BE','BZ') "
            + "AND b.trade_date=(SELECT max(trade_date) FROM broker_delivery_volumes WHERE broker_name='nse') "
            // The market-cap file lists companies only, which leaves out ETFs; without one every traded symbol is listed.
            + "AND (NOT EXISTS (SELECT 1 FROM mcap_daily) OR b.symbol IN (SELECT symbol FROM mcap_daily)) "
            + "AND NOT EXISTS (SELECT 1 FROM industry_classification c WHERE c.symbol=upper(b.symbol)) "
            + "GROUP BY b.symbol ORDER BY max(b.traded_value) DESC NULLS LAST"));
    }

    private static Integer pick(Map<String, Integer> h, String... k) { for (String x : k) if (h.containsKey(x)) return h.get(x); return null; }

    private void log(long userId, String file, String type, String status, int total, int ok, String error) {
        jdbc.update("INSERT INTO upload_logs(user_id,file_name,data_type,source,status,total_records,imported_records,failed_records,error_message,uploaded_at,created_at) "
            + "VALUES (?,?,?,'UPLOAD',?,?,?,?,?,now()::text,now()::text)", userId, file, type, status, total, ok, total - ok, error);
    }

    public List<Map<String, Object>> recentUploads() {
        return jdbc.queryForList("SELECT id, file_name, data_type, status, total_records, imported_records, failed_records, error_message, uploaded_at "
            + "FROM upload_logs WHERE data_type IN ('DELIVERY','INDUSTRY_CLASSIFICATION','STOCK_PICKS') ORDER BY id DESC LIMIT 30");
    }
}
