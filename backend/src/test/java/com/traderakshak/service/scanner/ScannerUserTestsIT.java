package com.traderakshak.service.scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Diagnostic: runs the two acceptance strategies against the LOCAL database, read-only, and prints
 * matches and every indicator value so they can be compared with Chartink. No Spring context, no
 * Flyway, no writes.
 */
class ScannerUserTestsIT {

    private static final ObjectMapper M = new ObjectMapper();

    static final String TEST1 = """
        {"items":[
         {"type":"condition","left":{"kind":"price","timeframe":"W","field":"close"},"op":"<",
          "right":{"kind":"indicator","timeframe":"W","indicator":"EMA","params":{"source":"close","period":20}}},
         {"type":"condition","join":"AND","left":{"kind":"price","field":"close"},"op":"<",
          "right":{"kind":"indicator","indicator":"EMA","params":{"source":"close","period":20}}},
         {"type":"condition","join":"AND","left":{"kind":"price","field":"close"},"op":"<",
          "right":{"kind":"indicator","indicator":"EMA","params":{"source":"close","period":50}}},
         {"type":"condition","join":"AND","left":{"kind":"indicator","indicator":"RSI","params":{"period":14}},"op":"<",
          "right":{"kind":"number","value":40}},
         {"type":"condition","join":"AND","left":{"kind":"indicator","indicator":"RSI","params":{"period":14}},"op":">",
          "right":{"kind":"number","value":20}},
         {"type":"condition","join":"AND","left":{"kind":"indicator","indicator":"MACD_LINE","params":{"slow":26,"fast":12,"signal":9}},"op":"<",
          "right":{"kind":"indicator","indicator":"MACD_SIGNAL","params":{"slow":26,"fast":12,"signal":9}}},
         {"type":"condition","join":"AND","left":{"kind":"indicator","indicator":"MACD_HIST","params":{"slow":26,"fast":12,"signal":9}},"op":"<",
          "right":{"kind":"number","value":0}},
         {"type":"condition","join":"AND","left":{"kind":"price","field":"volume"},"op":">",
          "right":{"kind":"indicator","indicator":"SMA","params":{"source":"volume","period":20},"multiplier":1.5}},
         {"type":"condition","join":"AND","left":{"kind":"price","field":"close"},"op":">","right":{"kind":"number","value":100}}
        ]}""";

    static final String TEST2 = """
        {"items":[
         {"type":"condition","left":{"kind":"indicator","indicator":"STOCH_K","params":{"period":14,"smoothing":3}},"op":">",
          "right":{"kind":"indicator","indicator":"STOCH_D","params":{"period":14,"smoothing":3}}},
         {"type":"condition","join":"AND","left":{"kind":"indicator","indicator":"STOCH_K","offset":1,"params":{"period":14,"smoothing":3}},"op":"<=",
          "right":{"kind":"indicator","indicator":"STOCH_D","offset":1,"params":{"period":14,"smoothing":3}}},
         {"type":"condition","join":"AND","left":{"kind":"indicator","indicator":"STOCH_K","params":{"period":14,"smoothing":3}},"op":"<",
          "right":{"kind":"number","value":50}},
         {"type":"condition","join":"AND","left":{"kind":"price","field":"close"},"op":">","right":{"kind":"number","value":20}},
         {"type":"condition","join":"AND","left":{"kind":"price","field":"close"},"op":"<","right":{"kind":"number","value":300}}
        ]}""";

    private static ScannerService service() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
            "jdbc:postgresql://localhost:5432/traderakshak", "postgres", "123456");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        return new ScannerService(jdbc, M, null);
    }

    /** The F&O volume sell example (Stoch RSI bearish cross above 80), {@code back} sessions before the newest candle. */
    private static String fnoSell(int back) {
        String k = "{'kind':'indicator','indicator':'STOCH_RSI_K','offset':" + back + "}", d = k.replace("_K", "_D");
        String vol = "{'kind':'price','field':'volume','offset':%d}", close = "{'kind':'price','field':'close','offset':%d}";
        String avg = "{'kind':'indicator','indicator':'SMA','params':{'source':'volume','period':20},'offset':" + (back + 1) + "}";
        String c = "{'type':'condition','join':'AND','left':%s,'op':'%s','right':%s}", n80 = "{'kind':'number','value':80}";
        return ("{'items':[" + String.join(",",
            c.formatted(vol.formatted(back), ">", avg), c.formatted(vol.formatted(back), ">", vol.formatted(back + 1)),
            c.formatted(close.formatted(back), "<", close.formatted(back + 1)), c.formatted(k, "crosses_below", d),
            c.formatted(k, ">", n80), c.formatted(d, ">", n80)) + "]}").replace('\'', '"');
    }

    @Test
    void fnoVolumeSellExample() throws Exception {
        ScannerService svc = service();
        for (int back = 0; back <= 5; back++) {
            Map<String, Object> r = svc.scan(new ScannerService.ScanRequest(M.readTree(fnoSell(back)), "FNO", null, false, null), 1L);
            org.junit.jupiter.api.Assertions.assertNull(r.get("errors"));
            List<?> rows = (List<?>) r.get("rows");
            System.out.println("FNOSELL back=" + back + " as_of=" + r.get("as_of") + " evaluated=" + r.get("evaluated") + " "
                + rows.stream().map(x -> String.valueOf(((Map<?, ?>) x).get("symbol"))).sorted().toList());
        }
    }

    @Test
    void runBothTests() throws Exception {
        ScannerService svc = service();
        run(svc, "TEST 1 (bearish)", TEST1, "ALL_CASH", List.of("RELIANCE", "HDFCBANK", "TATAPOWER"));
        run(svc, "TEST 2 (stochastic crossover)", TEST2, "ALL_CASH", List.of("TATAPOWER", "IDEA", "NHPC"));

        // Optional: SCAN_DUMP_DIR=<dir> writes both results as JSON (for a UI mock) and replays any
        // payload the page posted, saved there as ui-payload-*.json, through the real engine.
        String dir = System.getenv("SCAN_DUMP_DIR");
        if (dir == null) return;
        java.nio.file.Path d = java.nio.file.Path.of(dir);
        for (int i = 1; i <= 2; i++) {
            JsonNode def = M.readTree(i == 1 ? TEST1 : TEST2);
            M.writeValue(d.resolve("scan-test" + i + ".json").toFile(),
                svc.scan(new ScannerService.ScanRequest(def, "ALL_CASH", null, false, null), 1L));
        }
        try (var files = java.nio.file.Files.list(d)) {
            for (java.nio.file.Path f : files.filter(x -> x.getFileName().toString().startsWith("ui-payload-")).sorted().toList()) {
                JsonNode body = M.readTree(f.toFile());
                Map<String, Object> r = svc.scan(new ScannerService.ScanRequest(body.path("definition"),
                    body.path("universe").asText(), null, false, null), 1L);
                System.out.println("UI-REPLAY " + f.getFileName() + " errors=" + r.get("errors") + " matched=" + r.get("matched")
                    + " | READABLE " + r.get("readable"));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void run(ScannerService svc, String title, String json, String universe, List<String> probe) throws Exception {
        JsonNode def = M.readTree(json);
        Map<String, Object> r = svc.scan(new ScannerService.ScanRequest(def, universe, null, false, null), 1L);
        System.out.println("\n==== " + title + " ====");
        System.out.println("READABLE " + r.get("readable"));
        System.out.println("universe=" + r.get("universe_size") + " evaluated=" + r.get("evaluated") + " matched=" + r.get("matched")
            + " not_enough_history=" + r.get("not_enough_history") + " no_data=" + r.get("no_data")
            + " as_of=" + r.get("as_of") + " ms=" + r.get("elapsed_ms"));
        List<Map<String, Object>> cols = (List<Map<String, Object>>) r.get("columns");
        List<Map<String, Object>> rows = (List<Map<String, Object>>) r.get("rows");
        System.out.println("MATCHES " + rows.stream().map(x -> String.valueOf(x.get("symbol"))).toList());
        List<String> show = new ArrayList<>();
        rows.stream().limit(3).forEach(x -> show.add(String.valueOf(x.get("symbol"))));
        for (Map<String, Object> row : rows.stream().limit(3).toList()) print(row, cols);

        // Probe: well-known names, matched or not, with each condition's verdict.
        LocalDate from = LocalDate.now().minusDays(ScannerService.HISTORY_CALENDAR_DAYS);
        Map<String, Candles> data = svc.loadDaily(probe, from);
        List<String> errs = new ArrayList<>();
        ScanModel.Group g = ScanModel.parse(def, errs);
        for (String s : probe) {
            Candles c = data.get(s);
            if (c == null) { System.out.println("PROBE " + s + ": no data"); continue; }
            ScanEngine e = new ScanEngine(c);
            StringBuilder b = new StringBuilder("PROBE " + s + " " + c.lastDate() + " close=" + c.close[c.size() - 1]
                + " vol=" + (long) c.volume[c.size() - 1] + " -> " + e.evaluate(g));
            for (ScanModel.Expr x : ScanModel.expressions(g)) {
                b.append("\n    ").append(ScanModel.label(x, false)).append(" = ").append(fmt(e.shownValue(x)));
            }
            for (ScanModel.Node n : g.items()) {
                ScanModel.Condition cd = (ScanModel.Condition) n;
                b.append("\n    [").append(e.evaluate(cd)).append("] ").append(ScanModel.describe(cd));
            }
            System.out.println(b);
        }
    }

    @SuppressWarnings("unchecked")
    private static void print(Map<String, Object> row, List<Map<String, Object>> cols) {
        StringBuilder b = new StringBuilder("ROW " + row.get("symbol") + " " + row.get("date") + " close=" + row.get("close")
            + " chg%=" + row.get("change_pct") + " vol=" + row.get("volume"));
        Map<String, Object> v = (Map<String, Object>) row.get("values");
        for (Map<String, Object> c : cols) b.append("\n    ").append(c.get("label")).append(" = ").append(v.get(c.get("key")));
        System.out.println(b);
    }

    private static String fmt(double v) {
        return Double.isNaN(v) ? "n/a" : String.format("%.4f", v);
    }
}
