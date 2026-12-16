package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** Between the tables and the shapes the page knows (tools/strategy-builder/src/types). */
@Component @RequiredArgsConstructor
class SbJson {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;

    /** A letter for the kind and 12 random characters. */
    static String id(char kind) {
        StringBuilder s = new StringBuilder().append(kind);
        for (int i = 0; i < 12; i++) s.append(LETTERS.charAt(RANDOM.nextInt(LETTERS.length())));
        return s.toString();
    }

    ObjectNode object() { return mapper.createObjectNode(); }
    ArrayNode array() { return mapper.createArrayNode(); }
    JsonNode tree(Object x) { return mapper.valueToTree(x); }

    JsonNode read(String text) {
        if (text == null) return NullNode.getInstance();
        try { return mapper.readTree(text); } catch (JsonProcessingException e) { throw new IllegalStateException("Stored JSON cannot be read", e); }
    }

    static String text(JsonNode n) { return n == null || n.isNull() || n.isMissingNode() ? null : n.toString(); }

    static String iso(Timestamp t) { return t == null ? null : t.toInstant().toString(); }

    /** The engine's time is the clock in India counted as if it were UTC; the tables keep that clock. */
    static LocalDateTime clock(long ms) { return LocalDateTime.ofEpochSecond(Math.floorDiv(ms, 1000L), 0, ZoneOffset.UTC); }
    static long ms(LocalDateTime t) { return t.toEpochSecond(ZoneOffset.UTC) * 1000; }

    // ── Trades ───────────────────────────────────────────────────────────────

    private static final String COLUMNS = "trade_no,symbol,direction,signal_ts,entry_ts,entry_price,exit_ts,exit_price,qty,sl,target,exit_reason,holding_bars,holding_days,"
        + "gross_pnl,charges,slippage,net_pnl,return_pct,entry_values_json,exit_values_json,ambiguous";

    /** {@code table} is backtest_trade or paper_trade. A trade already recorded stays as it was. */
    void saveTrades(String table, String key, String owner, JsonNode trades) {
        List<Object[]> rows = new ArrayList<>();
        for (JsonNode t : trades) rows.add(new Object[]{owner, Integer.parseInt(t.get("id").asText().substring(1)), t.get("symbol").asText(), t.get("direction").asText(),
            clock(t.get("signalTs").asLong()), clock(t.get("entryTs").asLong()), t.get("entryPrice").decimalValue(), clock(t.get("exitTs").asLong()), t.get("exitPrice").decimalValue(),
            t.get("qty").asLong(), decimal(t.get("initialSl")), decimal(t.get("initialTarget")), t.get("exitReason").asText(), t.get("holdingBars").asInt(), t.get("holdingDays").asInt(),
            t.get("grossPnl").decimalValue(), t.get("charges").decimalValue(), t.get("slippageCost").decimalValue(), t.get("netPnl").decimalValue(), t.get("returnPct").asDouble(),
            t.get("entryValues").toString(), t.get("exitValues").toString(), t.get("ambiguous").asBoolean()});
        jdbc.batchUpdate("INSERT INTO " + table + "(" + key + "," + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::json,?::json,?) ON CONFLICT (" + key + ",trade_no) DO NOTHING", rows);
    }

    private static BigDecimal decimal(JsonNode n) { return n == null || n.isNull() ? null : n.decimalValue(); }

    List<ObjectNode> trades(String table, String where, int versionNo, String timeframe, Object... args) {
        return jdbc.query("SELECT " + COLUMNS.replace("entry_values_json,exit_values_json", "entry_values_json::text,exit_values_json::text") + " FROM " + table + " WHERE " + where, (r, i) -> {
            ObjectNode t = object().put("id", "T%05d".formatted(r.getInt(1))).put("symbol", r.getString(2)).put("direction", r.getString(3)).put("versionNo", versionNo)
                .put("signalTs", ms(r.getObject(4, LocalDateTime.class))).put("entryTs", ms(r.getObject(5, LocalDateTime.class))).put("entryPrice", r.getDouble(6))
                .put("exitTs", ms(r.getObject(7, LocalDateTime.class))).put("exitPrice", r.getDouble(8)).put("qty", r.getLong(9));
            t.put("initialSl", r.getBigDecimal(10) == null ? null : Double.valueOf(r.getDouble(10))).put("initialTarget", r.getBigDecimal(11) == null ? null : Double.valueOf(r.getDouble(11)));
            t.put("exitReason", r.getString(12)).put("holdingBars", r.getInt(13)).put("holdingDays", r.getInt(14)).put("grossPnl", r.getDouble(15)).put("charges", r.getDouble(16))
                .put("slippageCost", r.getDouble(17)).put("netPnl", r.getDouble(18)).put("returnPct", r.getDouble(19));
            t.set("entryValues", read(r.getString(20)));
            t.set("exitValues", read(r.getString(21)));
            return t.put("timeframe", timeframe).put("ambiguous", r.getBoolean(22));
        }, args);
    }
}
