package com.traderakshak.service;

import com.traderakshak.service.OptionStrikeRules.Day;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.StreamSupport;

/** An Option Strike Price result as CSV or Excel: one row per contract and day, the columns of the screen. */
public final class OptionStrikeFile {

    private enum Kind {
        TEXT("General"), DATE("dd-mm-yyyy"), RUPEES("\"₹\"#,##0.00"), DECIMAL("0.00"), FINE("0.00000"),
        /** Whole numbers grouped the Indian way: 1,23,45,678. */
        WHOLE("[>=10000000]##\\,##\\,##\\,##0;[>=100000]##\\,##\\,##0;#,##0");

        final String format;
        Kind(String format) { this.format = format; }
    }

    /** One contract on one day, with the expiry it belongs to. */
    record Line(LocalDate expiry, Day day) {}

    private record Column(String label, Kind kind, Function<Line, Object> value) {
        static Column of(String label, Kind kind, Function<Day, Object> value) { return new Column(label, kind, l -> value.apply(l.day())); }
    }

    private record Head(String label, Kind kind) {}

    private final String symbol;
    private final List<Head> columns;
    private final List<Object[]> lines;

    private OptionStrikeFile(String symbol, List<Head> columns, List<Object[]> lines) {
        this.symbol = symbol;
        this.columns = columns;
        this.lines = lines;
    }

    /** The contracts that traded for the first time, one row each, from the rows of the screen. */
    static OptionStrikeFile firstTrades(String name, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) throw new OptionStrikeService.Refused("No contract traded for the first time on these dates, so there is nothing to download.");
        Map<String, Head> c = new LinkedHashMap<>();
        c.put("symbol", new Head("Stock", Kind.TEXT));
        c.put("company", new Head("Company", Kind.TEXT));
        c.put("strike", new Head("Strike Price (₹)", Kind.RUPEES));
        c.put("type", new Head("Option Type", Kind.TEXT));
        c.put("expiry", new Head("Expiry Date", Kind.DATE));
        c.put("contract", new Head("Contract", Kind.TEXT));
        c.put("date", new Head("First Traded On", Kind.DATE));
        c.put("days_to_expiry", new Head("Days to Expiry", Kind.WHOLE));
        c.put("open", new Head("First Price (₹)", Kind.RUPEES));
        c.put("high", new Head("High (₹)", Kind.RUPEES));
        c.put("low", new Head("Low (₹)", Kind.RUPEES));
        c.put("price", new Head("Closing Price (₹)", Kind.RUPEES));
        c.put("volume", new Head("Volume", Kind.WHOLE));
        c.put("oi", new Head("Position Opened (OI)", Kind.WHOLE));
        c.put("lot_size", new Head("Lot Size", Kind.WHOLE));
        c.put("lots", new Head("Lots Opened", Kind.WHOLE));
        c.put("turnover", new Head("Premium Turnover, estimated (₹)", Kind.WHOLE));
        c.put("underlying", new Head("Share Price (₹)", Kind.RUPEES));
        c.put("distance_pct", new Head("Strike from Share Price (%)", Kind.DECIMAL));
        c.put("iv", new Head("IV (%), calculated", Kind.DECIMAL));
        c.put("delta", new Head("Delta", Kind.FINE));
        c.put("gamma", new Head("Gamma", Kind.FINE));
        c.put("theta", new Head("Theta", Kind.DECIMAL));
        c.put("vega", new Head("Vega", Kind.DECIMAL));
        c.put("oi_now", new Head("OI Now", Kind.WHOLE));
        c.put("price_now", new Head("Latest Price (₹)", Kind.RUPEES));
        c.put("since_pct", new Head("Price Change Since (%)", Kind.DECIMAL));
        c.put("live", new Head("Live", Kind.TEXT));
        return new OptionStrikeFile(name, List.copyOf(c.values()), rows.stream().map(r -> c.entrySet().stream().map(e -> {
            Object v = r.get(e.getKey());
            return v == null ? null : v instanceof Boolean b ? (b ? "Yes" : "") : e.getValue().kind() == Kind.DATE ? LocalDate.parse(v.toString())
                : v instanceof Number n ? (Object) n.doubleValue() : v;
        }).toArray()).toList());
    }

    OptionStrikeFile(String symbol, List<Line> lines) {
        this(symbol, columns(symbol), lines);
    }

    private OptionStrikeFile(String symbol, List<Column> columns, Iterable<Line> lines) {
        this(symbol, columns.stream().map(c -> new Head(c.label(), c.kind())).toList(),
            StreamSupport.stream(lines.spliterator(), false).map(l -> columns.stream().map(c -> c.value().apply(l)).toArray()).toList());
    }

    private static List<Column> columns(String symbol) {
        return List.of(
            Column.of("Activity Date", Kind.DATE, Day::date),
            Column.of("Underlying", Kind.TEXT, d -> symbol),
            Column.of("Underlying Close (₹)", Kind.RUPEES, Day::underlying),
            new Column("Expiry Date", Kind.DATE, Line::expiry),
            new Column("Days to Expiry", Kind.WHOLE, l -> (double) ChronoUnit.DAYS.between(l.day().date(), l.expiry())),
            Column.of("Option Type", Kind.TEXT, d -> d.contract().type()),
            Column.of("Strike Price (₹)", Kind.RUPEES, d -> d.contract().strike()),
            new Column("Contract", Kind.TEXT, l -> OptionStrikeService.contractName(symbol, l.expiry(), l.day().contract())),
            Column.of("Previous Day OI", Kind.WHOLE, Day::prevOi),
            Column.of("Current OI", Kind.WHOLE, Day::oi),
            Column.of("Change in OI", Kind.WHOLE, Day::oiChange),
            Column.of("Change in OI (%)", Kind.DECIMAL, d -> OptionStrikeService.round(d.oiChangePct(), 2)),
            Column.of("Previous Option LTP (₹)", Kind.RUPEES, Day::prevPrice),
            Column.of("Current Option LTP (₹)", Kind.RUPEES, Day::price),
            Column.of("Option Price Change (%)", Kind.DECIMAL, d -> OptionStrikeService.round(d.pricePct(), 2)),
            Column.of("Volume", Kind.WHOLE, Day::volume),
            Column.of("Average Volume", Kind.WHOLE, d -> OptionStrikeService.round(d.avgVolume(), 0)),
            Column.of("Premium Turnover, estimated (₹)", Kind.WHOLE, d -> OptionStrikeService.round(d.turnover(), 0)),
            Column.of("IV (%), calculated", Kind.DECIMAL, d -> greek(d, OptionMath.Greeks::iv, 2)),
            Column.of("Delta", Kind.FINE, d -> greek(d, OptionMath.Greeks::delta, 3)),
            Column.of("Gamma", Kind.FINE, d -> greek(d, OptionMath.Greeks::gamma, 5)),
            Column.of("Theta", Kind.DECIMAL, d -> greek(d, OptionMath.Greeks::theta, 2)),
            Column.of("Vega", Kind.DECIMAL, d -> greek(d, OptionMath.Greeks::vega, 2)),
            Column.of("Build-up", Kind.TEXT, d -> d.buildUp().label),
            Column.of("Live", Kind.TEXT, d -> d.live() ? "Yes" : ""));
    }

    private static Double greek(Day d, Function<OptionMath.Greeks, Double> f, int places) {
        return d.greeks() == null ? null : OptionStrikeService.round(f.apply(d.greeks()), places);
    }

    public void csv(OutputStream out) throws IOException {
        Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        w.write('﻿');                        // without it Excel shows the rupee sign as other characters
        w.write(String.join(",", columns.stream().map(c -> '"' + c.label() + '"').toList()) + "\r\n");
        for (Object[] l : lines) w.write(String.join(",", Arrays.stream(l).map(OptionStrikeFile::text).toList()) + "\r\n");
        w.flush();
    }

    private static String text(Object v) {
        if (v == null) return "";
        if (v instanceof LocalDate d) return OptionStrikeService.DMY.format(d);
        if (v instanceof Double n) return new BigDecimal(String.valueOf(n)).stripTrailingZeros().toPlainString();
        return '"' + String.valueOf(v) + '"';
    }

    public void excel(OutputStream out) throws IOException {
        SXSSFWorkbook book = new SXSSFWorkbook(200);
        try {
            CellStyle head = book.createCellStyle();
            Font bold = book.createFont();
            bold.setBold(true);
            head.setFont(bold);
            Map<Kind, CellStyle> styles = new EnumMap<>(Kind.class);
            for (Kind k : Kind.values()) {
                CellStyle s = book.createCellStyle();
                s.setDataFormat(book.createDataFormat().getFormat(k.format));
                styles.put(k, s);
            }
            SXSSFSheet sheet = book.createSheet(symbol.replaceAll("[^A-Za-z0-9]", " ") + " options");
            Row top = sheet.createRow(0);
            for (int i = 0; i < columns.size(); i++) {
                Cell c = top.createCell(i);
                c.setCellValue(columns.get(i).label());
                c.setCellStyle(head);
                sheet.setColumnWidth(i, 256 * (columns.get(i).label().equals("Contract") ? 34 : Math.max(13, columns.get(i).label().length() + 4)));
            }
            sheet.createFreezePane(0, 1);
            int r = 1;
            for (Object[] l : lines) {
                Row row = sheet.createRow(r++);
                for (int i = 0; i < columns.size(); i++) {
                    Object v = l[i];
                    if (v == null) continue;
                    Cell c = row.createCell(i);
                    c.setCellStyle(styles.get(columns.get(i).kind()));
                    if (v instanceof LocalDate day) c.setCellValue(day);
                    else if (v instanceof Double n) c.setCellValue(n);
                    else c.setCellValue(String.valueOf(v));
                }
            }
            sheet.setAutoFilter(new CellRangeAddress(0, r - 1, 0, columns.size() - 1));
            book.write(out);
        } finally {
            book.dispose();
            book.close();
        }
    }
}
