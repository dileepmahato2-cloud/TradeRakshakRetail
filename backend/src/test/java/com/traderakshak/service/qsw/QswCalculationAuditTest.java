package com.traderakshak.service.qsw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.qsw.QswRules.Type;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Qualified Stocks strategy calculation, case by case: every operator at its boundary (just
 * below, equal, just above), the data types an upload can hold, empty values, AND / OR / brackets,
 * the base filter and its counts, duplicate symbols, the plain-English text and a 1,000-stock file.
 *
 * <p>Every case is one row of a table - rule, input, expected, actual, pass or fail - written to
 * target/qsw-calculation-cases.csv, and the test fails if any row does.
 */
class QswCalculationAuditTest {

    static final ObjectMapper M = new ObjectMapper();
    static final List<String[]> TABLE = new ArrayList<>();
    static final List<String> FAILED = new ArrayList<>();

    static JsonNode j(String s) {
        try { return M.readTree(s.replace('\'', '"')); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static JsonNode rule(String col, String op, String value) {
        return j("{'type':'rule','column':'" + col + "','op':'" + op + "','value':" + value + "}");
    }

    static String num(double d) { return "{'kind':'number','number':" + d + "}"; }

    static JsonNode group(String op, JsonNode... items) {
        var g = M.createObjectNode().put("type", "group").put("op", op);
        var a = g.putArray("items");
        for (JsonNode i : items) a.add(i);
        return g;
    }

    static void check(String area, String ruleText, String input, Object expected, Object actual) {
        boolean pass = Objects.equals(expected, actual);
        TABLE.add(new String[]{area, ruleText, input, String.valueOf(expected), String.valueOf(actual), pass ? "PASS" : "FAIL"});
        if (!pass) FAILED.add(area + " | " + ruleText + " | " + input + " | expected " + expected + " got " + actual);
    }

    static boolean pass(JsonNode rules, Map<String, Object> row, Map<String, Object> prev) {
        return QswRules.evaluate(rules.has("items") ? rules : group("AND", rules), row, prev).passed();
    }

    // ── a) Operators at the boundary ─────────────────────────────────────────

    @Test
    void operatorsAtTheBoundary() {
        Object[][] ops = {
            {"gt", new boolean[]{false, false, true}}, {"lt", new boolean[]{true, false, false}},
            {"gte", new boolean[]{false, true, true}}, {"lte", new boolean[]{true, true, false}},
            {"eq", new boolean[]{false, true, false}}, {"ne", new boolean[]{true, false, true}}};
        double[] inputs = {44.99, 45, 45.01};
        for (Object[] o : ops) {
            JsonNode r = rule("RSI", (String) o[0], num(45));
            for (int i = 0; i < 3; i++)
                check("operator", QswRules.describe(group("AND", r)), "RSI=" + inputs[i], ((boolean[]) o[1])[i], pass(r, row("RSI", inputs[i]), null));
        }
        JsonNode between = j("{'type':'rule','column':'RSI','op':'between','value':" + num(40) + ",'value2':" + num(60) + "}");
        double[] b = {39.99, 40, 40.01, 59.99, 60, 60.01};
        boolean[] bWant = {false, true, true, true, true, false};
        for (int i = 0; i < b.length; i++)
            check("operator", QswRules.describe(group("AND", between)), "RSI=" + b[i], bWant[i], pass(between, row("RSI", b[i]), null));

        // Crosses: previous at or below the level AND today above it (and the opposite for below).
        JsonNode up = rule("RSI", "crosses_above", num(45)), down = rule("RSI", "crosses_below", num(45));
        double[][] upCases = {{44, 46, 1}, {45, 46, 1}, {45.01, 46, 0}, {44, 45, 0}, {44, 45.01, 1}, {46, 47, 0}};
        for (double[] c : upCases)
            check("operator", QswRules.describe(group("AND", up)), "before=" + c[0] + " now=" + c[1], c[2] == 1, pass(up, row("RSI", c[1]), row("RSI", c[0])));
        double[][] downCases = {{46, 44, 1}, {45, 44, 1}, {44.99, 44, 0}, {46, 45, 0}, {46, 44.99, 1}, {44, 43, 0}};
        for (double[] c : downCases)
            check("operator", QswRules.describe(group("AND", down)), "before=" + c[0] + " now=" + c[1], c[2] == 1, pass(down, row("RSI", c[1]), row("RSI", c[0])));
        // Crossing a column: Price crosses above EMA 20.
        JsonNode upCol = rule("Price", "crosses_above", "{'kind':'column','column':'EMA 20'}");
        check("operator", QswRules.describe(group("AND", upCol)), "before 98<99, now 105>100", true,
            pass(upCol, row("Price", 105.0, "EMA 20", 100.0), row("Price", 98.0, "EMA 20", 99.0)));

        // Only one data point: never qualifies, and the outcome says why.
        QswRules.Outcome one = QswRules.evaluate(group("AND", up), row("RSI", 50.0), null);
        check("operator", "RSI crosses above 45", "now=50, no previous upload", "false/noHistory", one.passed() + (one.noHistory() ? "/noHistory" : ""));
        QswRules.Outcome gone = QswRules.evaluate(group("AND", up), row("RSI", 50.0), row("Volume", 1.0));
        check("operator", "RSI crosses above 45", "now=50, previous upload lacks RSI", "false/noHistory", gone.passed() + (gone.noHistory() ? "/noHistory" : ""));

        // between: min above max is refused when saved.
        String refused;
        try {
            QswRules.clean(group("AND", j("{'type':'rule','column':'RSI','op':'between','value':" + num(60) + ",'value2':" + num(40) + "}")),
                Map.of("RSI", Type.NUMBER), false);
            refused = "saved";
        } catch (IllegalArgumentException e) { refused = "refused"; }
        check("operator", "RSI is between 60 and 40", "(save)", "refused", refused);
        // ...and a range read from two columns that comes out reversed matches nothing.
        JsonNode colRange = j("{'type':'rule','column':'Price','op':'between','value':{'kind':'column','column':'High'},'value2':{'kind':'column','column':'Low'}}");
        check("operator", "Price is between High and Low", "High=110 Low=90 Price=100 (reversed range)", false, pass(colRange, row("Price", 100.0, "High", 110.0, "Low", 90.0), null));
        check("operator", "Price is between Low and High", "Low=90 High=110 Price=110", true,
            pass(j("{'type':'rule','column':'Price','op':'between','value':{'kind':'column','column':'Low'},'value2':{'kind':'column','column':'High'}}"),
                row("Price", 110.0, "High", 110.0, "Low", 90.0), null));

        // = and != on decimals: a tolerance, not exact bits.
        double sum = 0.1 + 0.2;   // 0.30000000000000004
        check("operator", "X equals 0.3", "X=0.1+0.2", true, pass(rule("X", "eq", num(0.3)), row("X", sum), null));
        check("operator", "X does not equal 0.3", "X=0.1+0.2", false, pass(rule("X", "ne", num(0.3)), row("X", sum), null));
        check("operator", "X is greater than 0.3", "X=0.1+0.2", false, pass(rule("X", "gt", num(0.3)), row("X", sum), null));
        check("operator", "X equals 1,000,000.1", "X=1000000.1000000001", true, pass(rule("X", "eq", num(1000000.1)), row("X", 1000000.1000000001), null));
        check("operator", "X equals 45", "X=45.0001", false, pass(rule("X", "eq", num(45)), row("X", 45.0001), null));

        // Text: case and extra spaces ignored.
        JsonNode sec = rule("Sector", "eq", "{'kind':'text','text':'Financial Services'}");
        check("operator", "Sector is Financial Services", "'  financial   SERVICES '", true, pass(sec, row("Sector", "  financial   SERVICES "), null));
        check("operator", "Sector is Financial Services", "'Financial Service'", false, pass(sec, row("Sector", "Financial Service"), null));
        check("operator", "Sector is not Financial Services", "'FINANCIAL SERVICES'", false,
            pass(rule("Sector", "ne", "{'kind':'text','text':'Financial Services'}"), row("Sector", "FINANCIAL SERVICES"), null));
        check("operator", "Sector is not Banking", "'IT'", true, pass(rule("Sector", "ne", "{'kind':'text','text':'Banking'}"), row("Sector", "IT"), null));
        check("operator", "Sector equals Industry", "'Banking' / ' banking'", true,
            pass(rule("Sector", "eq", "{'kind':'column','column':'Industry'}"), row("Sector", "Banking", "Industry", " banking"), null));
    }

    // ── b) Data types ────────────────────────────────────────────────────────

    static QswFile.Parsed parse(String csv) { return QswFile.read("t.csv", csv.getBytes(StandardCharsets.UTF_8)); }

    @Test
    void dataTypes() {
        // Numbers are numbers: "9" is not greater than "10".
        QswFile.Parsed p = parse("Symbol,Stock Name,Price,Rank\nAAA,A,10,9\nBBB,B,10,10\n");
        assertTrue(p.ok(), p.errors().toString());
        Map<String, Object> a = p.rows().get(0).values();
        check("type", "Rank is greater than 10", "Rank=\"9\"", false, pass(rule("Rank", "gt", num(10)), a, null));
        check("type", "Rank is less than 10", "Rank=\"9\"", true, pass(rule("Rank", "lt", num(10)), a, null));
        check("type", "Rank column type", "\"9\",\"10\"", "NUMBER", p.columns().get(3).type().name());

        // Formats an upload can carry.
        String[][] formats = {{"1,250,000", "1250000"}, {"1,25,000", "125000"}, {"12%", "12"}, {"12.5 %", "12.5"},
            {"₹ 1,200", "1200"}, {"Rs. 99", "99"}, {"INR 50", "50"}, {"50 INR", "50"}, {"$12.40", "12.4"}, {"€7", "7"},
            {"1 250", "1250"}, {"(45)", "-45"}, {"−3", "-3"}, {"+7", "7"}, {" 3.0 ", "3"}, {"1e3", "1000"},
            {"abc", "null"}, {"12abc", "null"}, {"1.2.3", "null"}, {"", "null"}};
        for (String[] f : formats) {
            Double d = QswFile.number(f[0]);
            check("type", "read number", "\"" + f[0] + "\"", f[1], d == null ? "null" : QswRules.number(d).replace(",", ""));
        }

        // Empty, N/A, "-" and text in a number column: the rule is false for that stock, the file still
        // loads, and the run counts the stock as skipped for missing data.
        QswFile.Parsed q = parse("Symbol,Stock Name,Price,RSI\nAAA,A,10,40\nBBB,B,11,\nCCC,C,12,N/A\nDDD,D,13,-\nEEE,E,14,oops\nFFF,F,15,30\nGGG,G,16,—\nHHH,H,17,#N/A\nIII,I,18,35\nJJJ,J,19,38\n");
        check("type", "file with empty / N/A / - / text in RSI", "10 rows", "saved, 1 warning", (q.ok() ? "saved" : "refused") + ", " + q.warnings().size() + " warning");
        check("type", "RSI column type with 6 placeholders", "RSI", "NUMBER", q.columns().get(3).type().name());
        JsonNode rsiLow = group("AND", rule("RSI", "lt", num(39)));
        Map<Integer, Map<String, Object>> rows = new LinkedHashMap<>();
        q.rows().forEach(r -> rows.put(r.rowNo(), r.values()));
        QswRules.RunResult rr = QswRules.run(QswRules.emptyGroup(), rsiLow, rows, null, "Symbol");
        check("type", "RSI is less than 39", "AAA 40, 6 missing, FFF 30, III 35, JJJ 38", "3 qualified, 6 skipped",
            rr.qualified().size() + " qualified, " + rr.skippedMissing() + " skipped");
        for (String sym : List.of("BBB", "CCC", "DDD", "EEE", "GGG", "HHH")) {
            Map<String, Object> r = q.rows().stream().filter(x -> sym.equals(x.values().get("Symbol"))).findFirst().orElseThrow().values();
            QswRules.Outcome o = QswRules.evaluate(rsiLow, r, null);
            check("type", "RSI is less than 39", sym + " RSI=missing", "false/missing", o.passed() + (o.missing() ? "/missing" : ""));
        }
        // "is not" on a missing value is false too: nothing is known about it.
        check("type", "RSI does not equal 40", "RSI=missing", false, pass(rule("RSI", "ne", num(40)), row("RSI", null), null));
        check("type", "Sector is not Banking", "Sector=missing", false, pass(rule("Sector", "ne", "{'kind':'text','text':'Banking'}"), row("Sector", null), null));
        // A column the row does not have at all.
        check("type", "RSI is less than 39", "row has no RSI", false, pass(rule("RSI", "lt", num(39)), row("Volume", 5.0), null));
        // Price must still be a number: the Telegram message needs it.
        check("type", "Price \"abc\"", "(upload)", "refused", parse("Symbol,Stock Name,Price\nAAA,A,abc\n").ok() ? "saved" : "refused");

        // Column with column: both must be numbers (or both text).
        Map<String, Type> cols = Map.of("Price", Type.NUMBER, "EMA 20", Type.NUMBER, "Sector", Type.TEXT);
        check("type", "Price is greater than EMA 20", "Price=105 EMA=100", true,
            pass(rule("Price", "gt", "{'kind':'column','column':'EMA 20'}"), row("Price", 105.0, "EMA 20", 100.0), null));
        check("type", "Price is greater than EMA 20", "Price=100 EMA=100", false,
            pass(rule("Price", "gt", "{'kind':'column','column':'EMA 20'}"), row("Price", 100.0, "EMA 20", 100.0), null));
        String mixed;
        try { QswRules.clean(group("AND", rule("Price", "eq", "{'kind':'column','column':'Sector'}")), cols, false); mixed = "saved"; }
        catch (IllegalArgumentException e) { mixed = "refused"; }
        check("type", "Price equals Sector (number vs text)", "(save)", "refused", mixed);
        String textGt;
        try { QswRules.clean(group("AND", rule("Sector", "gt", num(5))), cols, false); textGt = "saved"; }
        catch (IllegalArgumentException e) { textGt = "refused"; }
        check("type", "Sector is greater than 5 (text column)", "(save)", "refused", textGt);
    }

    // ── c) Combining rules ───────────────────────────────────────────────────

    static final JsonNode A = rule("RSI", "lt", num(45)), B = rule("Volume", "gt", num(1_000_000)), C = rule("Price", "gt", num(100));

    @Test
    void combiningRules() {
        Map<String, Object> aOnly = row("RSI", 40.0, "Volume", 10.0, "Price", 50.0);   // A true, B false, C false
        // "A OR B AND C": AND first, so A OR (B AND C) - true. With brackets (A OR B) AND C - false.
        check("combine", "A OR (B AND C)", "A=T B=F C=F", true, pass(group("OR", A, group("AND", B, C)), aOnly, null));
        check("combine", "(A OR B) AND C", "A=T B=F C=F", false, pass(group("AND", group("OR", A, B), C), aOnly, null));
        check("combine", "A AND B", "A=T B=F", false, pass(group("AND", A, B), aOnly, null));
        check("combine", "A OR B", "A=T B=F", true, pass(group("OR", A, B), aOnly, null));
        check("combine", "describe A OR (B AND C)", "",
            "RSI is less than 45 OR (Volume is greater than 1,000,000 AND Price is greater than 100)", QswRules.describe(group("OR", A, group("AND", B, C))));

        // Deep nesting: four levels, A AND (B OR (C AND (A OR B))).
        JsonNode deep = group("AND", A, group("OR", B, group("AND", C, group("OR", A, B))));
        check("combine", "A AND (B OR (C AND (A OR B)))", "A=T B=F C=T", true, pass(deep, row("RSI", 40.0, "Volume", 10.0, "Price", 150.0), null));
        check("combine", "A AND (B OR (C AND (A OR B)))", "A=T B=F C=F", false, pass(deep, aOnly, null));
        check("combine", "A AND (B OR (C AND (A OR B)))", "A=F B=T C=T", false, pass(deep, row("RSI", 50.0, "Volume", 2e6, "Price", 150.0), null));
        String tooDeep;
        try {
            QswRules.clean(group("AND", group("AND", group("AND", group("AND", group("AND", A))))), null, false);
            tooDeep = "saved";
        } catch (IllegalArgumentException e) { tooDeep = "refused"; }
        check("combine", "five levels of brackets", "(save)", "refused", tooDeep);

        // An empty bracket is ignored: inside an OR it must not let every stock through.
        JsonNode emptyInOr = group("OR", A, group("AND"));
        check("combine", "A OR ()", "A=F", false, pass(emptyInOr, row("RSI", 50.0), null));
        check("combine", "A OR ()", "A=T", true, pass(emptyInOr, row("RSI", 40.0), null));
        check("combine", "A AND ()", "A=F", false, pass(group("AND", A, group("OR")), row("RSI", 50.0), null));
        check("combine", "() (no rules)", "any", true, pass(group("AND"), row("RSI", 50.0), null));
        check("combine", "save: A OR () drops the empty bracket", "", 1, QswRules.clean(emptyInOr, null, false).path("items").size());
        check("combine", "single rule A", "A=T", true, pass(group("AND", A), aOnly, null));
        // A deleted rule is simply not in the list: the result is that of the rules that are left.
        check("combine", "A AND B, B deleted", "A=T B=F", true, pass(group("AND", A), aOnly, null));

        // Reordering never changes the result: the same logic, A op (B op' C), written in every order
        // the rules and the bracket can be listed in.
        Random rnd = new Random(7);
        int differences = 0;
        for (int n = 0; n < 200; n++) {
            Map<String, Object> r = row("RSI", 30 + rnd.nextDouble() * 30, "Volume", rnd.nextDouble() * 2e6, "Price", 50 + rnd.nextDouble() * 100);
            for (String op : List.of("AND", "OR")) {
                Boolean first = null;
                Set<String> firstMatched = null;
                String inner = op.equals("AND") ? "OR" : "AND";
                List<JsonNode> orders = List.of(group(op, A, group(inner, B, C)), group(op, A, group(inner, C, B)),
                    group(op, group(inner, B, C), A), group(op, group(inner, C, B), A));
                for (JsonNode g : orders) {
                    QswRules.Outcome o = QswRules.evaluate(g, r, null);
                    if (first == null) { first = o.passed(); firstMatched = new HashSet<>(o.matched()); }
                    else if (first != o.passed() || !firstMatched.equals(new HashSet<>(o.matched()))) differences++;
                }
            }
        }
        check("combine", "4 orders x AND/OR x 200 random rows", "same result and matched rules", 0, differences);
    }

    // ── d) Base filter and e) results ────────────────────────────────────────

    static Map<Integer, Map<String, Object>> rowsOf(QswFile.Parsed p) {
        Map<Integer, Map<String, Object>> m = new LinkedHashMap<>();
        p.rows().forEach(r -> m.put(r.rowNo(), r.values()));
        return m;
    }

    @Test
    void baseFilterCountsAndResults() {
        QswFile.Parsed p = parse("Symbol,Stock Name,Price,Sector,RSI,Volume\n"
            + "AAA,A,120,Banking,40,2000000\n"      // base yes, rules yes
            + "BBB,B,120,IT,40,2000000\n"           // base no (sector), rules would pass
            + "CCC,C,120,Banking,50,2000000\n"      // base yes, rules no
            + "DDD,D,120,banking ,,2000000\n"       // base yes, RSI missing
            + "EEE,E,80,Banking,30,2000000\n");     // base no (price)
        JsonNode base = group("AND", rule("Sector", "eq", "{'kind':'text','text':'Banking'}"), rule("Price", "gte", num(100)));
        JsonNode rules = group("AND", rule("RSI", "lt", num(45)), rule("Volume", "gt", num(1_000_000)));
        QswRules.RunResult r = QswRules.run(base, rules, rowsOf(p), null, "Symbol");
        check("base filter", "Sector is Banking AND Price >= 100, then RSI < 45 AND Volume > 1,000,000", "5 stocks",
            "total 5, after base 3, qualified 1, missing 1", "total " + r.total() + ", after base " + r.afterBase() + ", qualified "
                + r.qualified().size() + ", missing " + r.skippedMissing());
        check("base filter", "qualified <= after base <= total", "", true, r.qualified().size() <= r.afterBase() && r.afterBase() <= r.total());
        check("base filter", "BBB passes the rules but not the base filter", "", false, r.qualified().containsKey(3));
        check("result", "AAA lists the rules it matched", "",
            "[RSI is less than 45, Volume is greater than 1,000,000]", r.qualified().get(2).toString());
        check("base filter", "empty base filter", "", 5, QswRules.run(QswRules.emptyGroup(), rules, rowsOf(p), null, "Symbol").afterBase());

        // Duplicate symbol: a warning, and the latest row is used.
        QswFile.Parsed d = parse("Symbol,Stock Name,Price,RSI\nAAA,A,100,60\nBBB,B,100,40\naaa,A again,100,30\n");
        check("result", "AAA twice in the upload", "rows 2 and 4", "saved, 2 rows, 1 warning",
            (d.ok() ? "saved" : "refused") + ", " + d.rows().size() + " rows, " + d.warnings().size() + " warning");
        Map<String, Object> aaa = d.rows().stream().filter(x -> "AAA".equals(x.values().get("Symbol"))).findFirst().orElseThrow().values();
        check("result", "AAA uses the latest row", "RSI 60 then 30", 30.0, aaa.get("RSI"));
        QswRules.RunResult dr = QswRules.run(QswRules.emptyGroup(), group("AND", rule("RSI", "lt", num(45))), rowsOf(d), null, "Symbol");
        check("result", "RSI is less than 45 on the de-duplicated file", "", "[3, 4]", dr.qualified().keySet().toString());

        // Same data, same strategy: same result, every time.
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 20; i++) seen.add(QswRules.run(base, rules, rowsOf(p), null, "Symbol").toString());
        check("result", "20 runs of the same strategy on the same file", "", 1, seen.size());

        // Crosses in a run: the stock with no earlier value is counted.
        Map<String, Map<String, Object>> prev = Map.of("AAA", row("Symbol", "AAA", "RSI", 50.0));
        QswRules.RunResult cr = QswRules.run(QswRules.emptyGroup(), group("AND", rule("RSI", "crosses_below", num(45))), rowsOf(p), prev, "Symbol");
        check("result", "RSI crosses below 45 (only AAA in the previous upload)", "", "qualified [2], no history 3, missing 1",
            "qualified " + cr.qualified().keySet() + ", no history " + cr.noHistory() + ", missing " + cr.skippedMissing());
    }

    // ── Plain English ────────────────────────────────────────────────────────

    @Test
    void plainEnglishMatchesWhatIsComputed() {
        String[][] cases = {
            {"gt", "RSI is greater than 45"}, {"lt", "RSI is less than 45"}, {"gte", "RSI is greater than or equal to 45"},
            {"lte", "RSI is less than or equal to 45"}, {"eq", "RSI equals 45"}, {"ne", "RSI does not equal 45"},
            {"crosses_above", "RSI crosses above 45 since the previous upload"}, {"crosses_below", "RSI crosses below 45 since the previous upload"}};
        for (String[] c : cases) check("text", c[0], "", c[1], QswRules.describe(group("AND", rule("RSI", c[0], num(45)))));
        check("text", "between", "", "RSI is between 40 and 60 (both included)",
            QswRules.describe(group("AND", j("{'type':'rule','column':'RSI','op':'between','value':" + num(40) + ",'value2':" + num(60) + "}"))));
        check("text", "text equals", "", "Sector is Banking", QswRules.describe(group("AND", rule("Sector", "eq", "{'kind':'text','text':'Banking'}"))));
        check("text", "text not equal", "", "Sector is not Banking", QswRules.describe(group("AND", rule("Sector", "ne", "{'kind':'text','text':'Banking'}"))));
    }

    // ── Speed: 1,000 stocks ──────────────────────────────────────────────────

    @Test
    void thousandStocks() {
        StringBuilder csv = new StringBuilder("Symbol,Stock Name,Price,Sector,RSI,Volume,EMA 20,Change %\n");
        Random rnd = new Random(42);
        String[] sectors = {"Banking", "IT", "Pharma", "Auto", "FMCG"};
        for (int i = 0; i < 1000; i++)
            csv.append("S").append(i).append(",Stock ").append(i).append(',').append(String.format(Locale.US, "%.2f", 50 + rnd.nextDouble() * 950)).append(',')
               .append(sectors[i % 5]).append(',').append(String.format(Locale.US, "%.1f", 20 + rnd.nextDouble() * 60)).append(",\"")
               .append(String.format(Locale.US, "%,d", rnd.nextInt(5_000_000))).append("\",").append(String.format(Locale.US, "%.2f", 50 + rnd.nextDouble() * 950))
               .append(',').append(String.format(Locale.US, "%.1f%%", rnd.nextDouble() * 10 - 5)).append('\n');
        long t0 = System.nanoTime();
        QswFile.Parsed p = QswFile.read("big.csv", csv.toString().getBytes(StandardCharsets.UTF_8));
        JsonNode base = group("AND", rule("Price", "gte", num(100)), rule("Sector", "ne", "{'kind':'text','text':'Auto'}"));
        JsonNode rules = group("OR", group("AND", rule("RSI", "lt", num(45)), rule("Volume", "gt", num(1_000_000))),
            group("AND", rule("Price", "gt", "{'kind':'column','column':'EMA 20'}"), j("{'type':'rule','column':'Change %','op':'between','value':" + num(0) + ",'value2':" + num(3) + "}")));
        QswRules.RunResult r = QswRules.run(base, rules, rowsOf(p), null, "Symbol");
        long ms = (System.nanoTime() - t0) / 1_000_000;
        // The same answer counted the slow, obvious way.
        int afterBase = 0, qualified = 0;
        for (QswFile.Row row : p.rows()) {
            Map<String, Object> v = row.values();
            double price = (Double) v.get("Price"), rsi = (Double) v.get("RSI"), vol = (Double) v.get("Volume"), ema = (Double) v.get("EMA 20"), ch = (Double) v.get("Change %");
            if (!(price >= 100 && !"Auto".equals(v.get("Sector")))) continue;
            afterBase++;
            if ((rsi < 45 && vol > 1_000_000) || (price > ema && ch >= 0 && ch <= 3)) qualified++;
        }
        check("speed", "1,000 stocks, 2 base + 4 rules in brackets", "parse + run", "ok", p.ok() && r.total() == 1000 ? "ok" : "failed: " + p.errors());
        check("speed", "1,000 stocks: counts match a plain loop", "", afterBase + "/" + qualified, r.afterBase() + "/" + r.qualified().size());
        check("speed", "1,000 stocks: under 2 seconds", ms + " ms", true, ms < 2000);
    }

    @AfterAll
    static void writeTable() throws Exception {
        StringBuilder b = new StringBuilder("area,rule,input,expected,actual,result\n");
        for (String[] r : TABLE) {
            for (int i = 0; i < r.length; i++) b.append(i == 0 ? "" : ",").append('"').append(r[i].replace("\"", "\"\"")).append('"');
            b.append('\n');
        }
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "qsw-calculation-cases.csv"), b.toString());
        System.out.println("Qualified Stocks calculation cases: " + TABLE.size() + ", failed " + FAILED.size());
        FAILED.forEach(f -> System.out.println("FAIL " + f));
        assertTrue(FAILED.isEmpty(), String.join("\n", FAILED));
    }
}
