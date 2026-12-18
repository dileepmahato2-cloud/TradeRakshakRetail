package com.traderakshak.service.qsw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.qsw.QswRules.Type;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class QswRulesTest {

    static final ObjectMapper M = new ObjectMapper();
    static final Map<String, Type> COLS = Map.of("RSI", Type.NUMBER, "Volume", Type.NUMBER, "Sector", Type.TEXT, "Price", Type.NUMBER,
        "EMA 20", Type.NUMBER);

    static JsonNode j(String s) { try { return M.readTree(s.replace('\'', '"')); } catch (Exception e) { throw new RuntimeException(e); } }

    static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static final JsonNode RSI_AND_VOL = j("{'type':'group','op':'AND','items':["
        + "{'type':'rule','column':'RSI','op':'lt','value':{'kind':'number','number':45}},"
        + "{'type':'rule','column':'Volume','op':'gt','value':{'kind':'number','number':1000000}}]}");

    @Test void readsOutInPlainEnglish() {
        assertEquals("RSI is less than 45 AND Volume is greater than 1,000,000", QswRules.describe(RSI_AND_VOL));
    }

    @Test void andNeedsBoth() {
        assertTrue(QswRules.evaluate(RSI_AND_VOL, row("RSI", 40.0, "Volume", 2_000_000.0), null).passed());
        assertFalse(QswRules.evaluate(RSI_AND_VOL, row("RSI", 40.0, "Volume", 900_000.0), null).passed());
    }

    @Test void orNeedsOneAndListsWhatMatched() {
        JsonNode or = j("{'type':'group','op':'OR','items':["
            + "{'type':'rule','column':'RSI','op':'lt','value':{'kind':'number','number':45}},"
            + "{'type':'rule','column':'Volume','op':'gt','value':{'kind':'number','number':1000000}}]}");
        QswRules.Outcome o = QswRules.evaluate(or, row("RSI", 60.0, "Volume", 2_000_000.0), null);
        assertTrue(o.passed());
        assertEquals(List.of("Volume is greater than 1,000,000"), o.matched());
        assertFalse(QswRules.evaluate(or, row("RSI", 60.0, "Volume", 10.0), null).passed());
    }

    @Test void bracketsGroup() {
        JsonNode g = j("{'type':'group','op':'AND','items':["
            + "{'type':'rule','column':'Sector','op':'eq','value':{'kind':'text','text':'Banking'}},"
            + "{'type':'group','op':'OR','items':["
            + "  {'type':'rule','column':'RSI','op':'lt','value':{'kind':'number','number':30}},"
            + "  {'type':'rule','column':'Price','op':'gt','value':{'kind':'column','column':'EMA 20'}}]}]}");
        assertEquals("Sector is Banking AND (RSI is less than 30 OR Price is greater than EMA 20)", QswRules.describe(g));
        assertTrue(QswRules.evaluate(g, row("Sector", "banking", "RSI", 50.0, "Price", 110.0, "EMA 20", 100.0), null).passed());
        assertFalse(QswRules.evaluate(g, row("Sector", "IT", "RSI", 20.0, "Price", 110.0, "EMA 20", 100.0), null).passed());
    }

    @Test void betweenAndComparisons() {
        JsonNode b = j("{'type':'group','op':'AND','items':[{'type':'rule','column':'Price','op':'between','value':{'kind':'number','number':100},'value2':{'kind':'number','number':500}}]}");
        assertEquals("Price is between 100 and 500 (both included)", QswRules.describe(b));
        assertTrue(QswRules.evaluate(b, row("Price", 100.0), null).passed());
        assertTrue(QswRules.evaluate(b, row("Price", 500.0), null).passed());
        assertFalse(QswRules.evaluate(b, row("Price", 501.0), null).passed());
        for (String[] c : new String[][]{{"gte", "45", "true"}, {"lte", "45", "true"}, {"eq", "45", "true"}, {"ne", "45", "false"}, {"gt", "45", "false"}}) {
            JsonNode g = j("{'type':'group','op':'AND','items':[{'type':'rule','column':'RSI','op':'" + c[0] + "','value':{'kind':'number','number':" + c[1] + "}}]}");
            assertEquals(Boolean.parseBoolean(c[2]), QswRules.evaluate(g, row("RSI", 45.0), null).passed(), c[0]);
        }
    }

    @Test void crossesUsesThePreviousUpload() {
        JsonNode x = j("{'type':'group','op':'AND','items':[{'type':'rule','column':'Price','op':'crosses_above','value':{'kind':'column','column':'EMA 20'}}]}");
        assertTrue(QswRules.evaluate(x, row("Price", 105.0, "EMA 20", 100.0), row("Price", 98.0, "EMA 20", 99.0)).passed());
        assertFalse(QswRules.evaluate(x, row("Price", 105.0, "EMA 20", 100.0), row("Price", 101.0, "EMA 20", 99.0)).passed());
        assertFalse(QswRules.evaluate(x, row("Price", 105.0, "EMA 20", 100.0), null).passed(), "no earlier upload, no cross");
        JsonNode below = j("{'type':'group','op':'AND','items':[{'type':'rule','column':'RSI','op':'crosses_below','value':{'kind':'number','number':30}}]}");
        assertTrue(QswRules.evaluate(below, row("RSI", 28.0), row("RSI", 33.0)).passed());
    }

    @Test void missingValuesNeverMatch() {
        assertFalse(QswRules.evaluate(RSI_AND_VOL, row("RSI", 40.0), null).passed());
    }

    @Test void emptyBaseFilterLetsEverythingThrough() {
        assertTrue(QswRules.evaluate(QswRules.emptyGroup(), row(), null).passed());
    }

    @Test void cleanRefusesBadRules() {
        assertThrows(IllegalArgumentException.class, () -> QswRules.clean(QswRules.emptyGroup(), COLS, false));
        assertThrows(IllegalArgumentException.class, () -> QswRules.clean(j("{'type':'group','op':'AND','items':[{'type':'rule','column':'Nope','op':'gt','value':{'kind':'number','number':1}}]}"), COLS, false));
        assertThrows(IllegalArgumentException.class, () -> QswRules.clean(j("{'type':'group','op':'AND','items':[{'type':'rule','column':'Sector','op':'gt','value':{'kind':'number','number':1}}]}"), COLS, false));
        assertThrows(IllegalArgumentException.class, () -> QswRules.clean(j("{'type':'group','op':'AND','items':[{'type':'rule','column':'RSI','op':'exec','value':{'kind':'number','number':1}}]}"), COLS, false));
        assertThrows(IllegalArgumentException.class, () -> QswRules.clean(j("{'type':'group','op':'XOR','items':[]}"), COLS, true));
        assertThrows(IllegalArgumentException.class, () -> QswRules.clean(j("{'type':'group','op':'AND','items':[{'type':'rule','column':'Price','op':'between','value':{'kind':'number','number':500},'value2':{'kind':'number','number':100}}]}"), COLS, false));
    }

    @Test void cleanDropsUnknownFieldsAndTextIsNeverRun() {
        JsonNode in = j("{'type':'group','op':'and','evil':'x','items':[{'type':'rule','column':'RSI','op':'lt','script':'System.exit(0)','value':{'kind':'number','number':'45'}}]}");
        JsonNode out = QswRules.clean(in, COLS, false);
        assertFalse(out.has("evil"));
        assertFalse(out.path("items").get(0).has("script"));
        assertEquals("AND", out.path("op").asText());
        assertEquals(45.0, out.path("items").get(0).path("value").path("number").asDouble());
    }

    @Test void numbersReadOut() {
        assertEquals("1,000,000", QswRules.number(1_000_000));
        assertEquals("45.5", QswRules.number(45.5));
    }
}
