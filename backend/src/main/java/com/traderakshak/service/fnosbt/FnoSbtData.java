package com.traderakshak.service.fnosbt;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * The F&amp;O list and candles for Short Selling Strategy Backtesting, in the shapes the prototype's
 * {@code window.TradeRakshakAdapter} asks for. Both the screen (through the adapter) and the
 * background job read candles here, so the two always see the same data.
 *
 * <p>Nothing is invented. A stock with no stored candles at an interval simply has no rows, and the
 * screen says "Historical data unavailable". Only daily (1440) and hourly (60) candles are stored;
 * every other interval returns nothing.
 *
 * <p>Times are IST clock time, as the candles are stored: hourly as "yyyy-MM-dd HH:mm", daily as
 * "yyyy-MM-dd".
 */
@Service
@RequiredArgsConstructor
public class FnoSbtData {

    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final JdbcTemplate jdbc;

    /**
     * Stocks with a stock future that has not expired, with the lot size of the nearest expiry and the
     * company name. F&amp;O start and end dates are not stored, so they are blank, which the
     * prototype reads as eligible throughout.
     */
    public List<Map<String, Object>> universe() {
        String today = LocalDate.now(IST).toString();
        return jdbc.query(
            "WITH f AS (SELECT underlying_symbol s, lot_size, row_number() OVER (PARTITION BY underlying_symbol "
          + "ORDER BY expiry_date::date) r FROM dhan_instruments WHERE instrument_type = 'FUTSTK' "
          + "AND underlying_symbol IS NOT NULL AND expiry_date::date >= ?::date) "
          + "SELECT f.s, f.lot_size, (SELECT max(sm.company_name) FROM stock_master sm WHERE sm.symbol = f.s) n "
          + "FROM f WHERE r = 1 ORDER BY f.s",
            (rs, i) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", rs.getString(1));
                int lot = rs.getInt(2);
                m.put("lot", rs.wasNull() || lot <= 0 ? null : lot);
                String n = rs.getString(3);
                m.put("name", n == null || n.isBlank() ? rs.getString(1) : n);
                m.put("from", "");
                m.put("to", "");
                return m;
            }, today);
    }

    /** True for the two intervals candles are stored at. */
    public static boolean stored(int interval) { return interval == 1440 || interval == 60; }

    /**
     * Candles per symbol, oldest first, as {@code [time, open, high, low, close, volume]}. All stored
     * history up to {@code to} (inclusive) is returned, so the indicator's warm-up can use candles
     * before the test period, exactly as it would with any loaded file.
     */
    public Map<String, List<Object[]>> candles(Collection<String> symbols, int interval, String to) {
        Map<String, List<Object[]>> out = new LinkedHashMap<>();
        if (!stored(interval) || symbols == null || symbols.isEmpty()) return out;
        String toDate = to == null || to.isBlank() ? "9999-12-31" : to;
        String[] arr = symbols.toArray(new String[0]);
        String sql = interval == 1440
            ? "SELECT symbol, trade_date, open, high, low, close, volume FROM broker_market_candles "
            + "WHERE candle_mode = 'DAILY' AND symbol = ANY(?) AND trade_date <= ? ORDER BY symbol, trade_date"
            : "SELECT symbol, candle_time, open, high, low, close, volume FROM broker_market_candles "
            + "WHERE candle_mode = 'INTRADAY' AND interval_key = '60' AND symbol = ANY(?) AND trade_date <= ? "
            + "ORDER BY symbol, candle_time";
        jdbc.query(con -> {
            var ps = con.prepareStatement(sql);
            ps.setArray(1, con.createArrayOf("text", arr));
            ps.setString(2, toDate);
            ps.setFetchSize(5000);
            return ps;
        }, rs -> {
            String t = rs.getString(2);
            if (t == null) return;
            String time = interval == 1440 ? t.substring(0, Math.min(10, t.length()))
                : t.replace('T', ' ').substring(0, Math.min(16, t.length()));
            out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(new Object[]{
                time, rs.getDouble(3), rs.getDouble(4), rs.getDouble(5), rs.getDouble(6), rs.getDouble(7)});
        });
        return out;
    }
}
