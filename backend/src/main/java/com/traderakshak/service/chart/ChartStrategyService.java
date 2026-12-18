package com.traderakshak.service.chart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.service.qsw.QswRules;
import com.traderakshak.service.qsw.QswService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.ZoneOffset;
import java.util.*;

/**
 * Saved Qualified Stocks strategies on the chart (Chart, phase 5). The strategy list and every look at
 * one go through {@link QswService}, so its visibility rules and view log apply unchanged. Judging uses
 * {@link ChartStrategies} (the table's rule engine on candle values from the shared formula module).
 */
@Service
@RequiredArgsConstructor
public class ChartStrategyService {

    private final QswService qsw;
    private final ChartService chart;
    private final ObjectMapper json;

    /** The strategies this login may see, with their rules in plain English and which columns the chart can work out. */
    public Map<String, Object> list(User u, String tf) {
        ChartTimeframe t = ChartTimeframe.of(tf == null ? "1D" : tf);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> s : qsw.strategies(u, null)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.get("id"));
            m.put("name", s.get("name"));
            m.put("owner", s.get("owner"));
            m.put("mine", s.get("mine"));
            m.put("base_text", s.get("base_text"));
            m.put("rules_text", s.get("rules_text"));
            m.put("columns", columns((JsonNode) s.get("base_filter"), (JsonNode) s.get("rules"), t));
            items.add(m);
        }
        return Map.of("items", items);
    }

    private static List<Map<String, Object>> columns(JsonNode base, JsonNode rules, ChartTimeframe tf) {
        Set<String> names = new LinkedHashSet<>(QswRules.columns(base));
        names.addAll(QswRules.columns(rules));
        List<Map<String, Object>> out = new ArrayList<>();
        for (String n : names) {
            ChartStrategies.Column c = ChartStrategies.column(n, tf);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", n);
            m.put("ok", c.ok());
            if (!c.ok()) m.put("reason", c.reason());
            out.add(m);
        }
        return out;
    }

    /**
     * The strategy on every candle the screen holds. When a rule uses a column the chart cannot work out
     * and the person has not chosen to ignore it, the answer is {"ok": false, "needs": [...]} naming
     * those columns, and nothing is judged.
     *
     * @param ignore column names whose rules are left out, comma separated
     * @param runId  a Qualified Stocks run to compare with (from its "Open chart" button), or null
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> run(User u, long id, String symbol, String tf, String before, Integer count, String ignore, Long runId) {
        Map<String, Object> s = qsw.getStrategy(u, id);
        JsonNode base = (JsonNode) s.get("base_filter"), rules = (JsonNode) s.get("rules");
        ChartTimeframe t = ChartTimeframe.of(tf);
        Set<String> drop = new LinkedHashSet<>();
        for (String c : (ignore == null ? "" : ignore).split(",")) if (!c.isBlank()) drop.add(c.trim());
        Set<String> names = new LinkedHashSet<>(QswRules.columns(base));
        names.addAll(QswRules.columns(rules));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", s.get("name"));
        out.put("base_text", s.get("base_text"));
        out.put("rules_text", s.get("rules_text"));
        List<Map<String, Object>> needs = new ArrayList<>();
        List<ChartStrategies.Column> cols = new ArrayList<>();
        for (String n : names) {
            ChartStrategies.Column c = ChartStrategies.column(n, t);
            if (c.ok()) cols.add(c);
            else if (!drop.contains(n)) needs.add(Map.of("column", n, "reason", c.reason()));
        }
        if (!needs.isEmpty()) { out.put("ok", false); out.put("needs", needs); return out; }
        JsonNode b = ChartStrategies.without(base, drop), r = ChartStrategies.without(rules, drop);
        if (!ChartStrategies.hasRules(b) && !ChartStrategies.hasRules(r))
            throw new IllegalArgumentException("Every rule of this strategy was left out, so there is nothing to check on the chart.");

        ChartService.Loaded l = chart.load(u, symbol, tf, before, count,
            ChartStrategies.warmUp(cols.stream().map(ChartStrategies.Column::name).toList()));
        Map<String, double[]> values = ChartStrategies.calculate(cols, l.bars());
        int end = l.bars().size() - (l.lastPartial() ? 1 : 0);
        List<Long> times = new ArrayList<>();
        List<List<String>> matched = new ArrayList<>();
        for (int i = l.from(); i < end; i++) {
            QswRules.Outcome o = ChartStrategies.judge(b, r, values, i);
            if (!o.passed()) continue;
            times.add(l.bars().get(i).start().toEpochSecond(ZoneOffset.UTC));
            matched.add(o.matched());
        }
        out.put("ok", true);
        out.put("ignored", drop);
        out.put("symbol", l.symbol().symbol());
        out.put("timeframe", t.code);
        out.put("times", times);
        out.put("matched", matched);
        if (end > 0) {
            QswRules.Outcome o = ChartStrategies.judge(b, r, values, end - 1);
            Map<String, Object> last = new LinkedHashMap<>();
            last.put("time", l.bars().get(end - 1).start().toEpochSecond(ZoneOffset.UTC));
            last.put("met", o.passed());
            last.put("matched", o.matched());
            last.put("missing", o.missing());
            last.put("values", ChartStrategies.row(values, end - 1));
            out.put("last", last);
        }
        if (runId != null) out.put("table", table(u, runId, l.symbol().symbol()));
        return out;
    }

    /** What a Qualified Stocks run said about this stock, with the values from the uploaded file. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> table(User u, long runId, String symbol) {
        Map<String, Object> res = qsw.result(u, runId);
        List<Map<String, Object>> cols = (List<Map<String, Object>>) res.get("columns");
        String symCol = cols.stream().filter(c -> "symbol".equals(c.get("role"))).map(c -> String.valueOf(c.get("name"))).findFirst().orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", runId);
        out.put("run_at", res.get("run_at"));
        Map<String, Object> upload = (Map<String, Object>) res.get("upload");
        out.put("file", upload == null ? null : upload.get("file_name"));
        Map<String, Object> row = null;
        for (Map<String, Object> st : (List<Map<String, Object>>) res.get("stocks"))
            if (symCol != null && symbol.equalsIgnoreCase(String.valueOf(st.get(symCol)))) { row = st; break; }
        out.put("qualified", row != null);
        if (row != null) {
            Map<String, Object> vals = new LinkedHashMap<>();
            row.forEach((k, v) -> { if (!k.startsWith("_")) vals.put(k, v); });
            out.put("values", vals);
            out.put("matched", row.get("_matched"));
        }
        return out;
    }
}
