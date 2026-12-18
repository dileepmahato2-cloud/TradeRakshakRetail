package com.traderakshak.service.insights;

import com.traderakshak.service.insights.InsightCatalog.Filters;
import com.traderakshak.service.insights.InsightCatalog.Metric;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class InsightCatalogTest {

    static final Filters NONE = new Filters(null, null, null, null, null, null);
    static final InsightScope SUPER = new InsightScope("SUPER_ADMIN", "TRUE", List.of(), true, List.of(), true, 1L);

    static InsightCatalog cat(InsightScope s, Filters f) {
        return new InsightCatalog(s, f, LocalDateTime.of(2026, 12, 18, 11, 0), Map.of(), 30);
    }

    @Test
    void everyNumberTheCatalogueDefinesIsWalkedByTheTests() throws Exception {
        String src = Files.readString(Path.of("src/main/java/com/traderakshak/service/insights/InsightCatalog.java"));
        int from = src.indexOf("public Metric metric("), to = src.indexOf("private Metric instParam(");
        Matcher m = Pattern.compile("case \"([a-z0-9_.]+)\"\\s*->").matcher(src.substring(from, to));
        Set<String> defined = new TreeSet<>();
        while (m.find()) defined.add(m.group(1));
        Set<String> walked = new TreeSet<>();
        for (String[] k : InsightKeys.all(LocalDate.of(2026, 12, 18), 5, 2)) walked.add(k[0]);
        assertEquals(defined, walked, "A number on the page must also be in InsightKeys, so the count-equals-list test covers it");
    }

    @Test
    void everyKeyResolvesForEveryRole() {
        for (InsightScope s : List.of(SUPER,
                new InsightScope("STAFF", "u.role_code NOT IN ('INSTITUTE','FACILITATOR','STUDENT')", List.of(), false, List.of(), true, 7L),
                new InsightScope("INSTITUTE", "(u.institution_id = ? AND u.role_code IN ('INSTITUTE','FACILITATOR','STUDENT'))", List.of(2L), false, List.of(2L), false, 10L),
                new InsightScope("FACILITATOR", "u.id IN (SELECT 1)", List.of(), false, List.of(), false, 11L))) {
            InsightCatalog c = cat(s, NONE);
            for (String[] k : InsightKeys.all(LocalDate.of(2026, 12, 18), 5, 2)) {
                Metric m = c.metric(k[0], k[1]);
                List<Object> args = new ArrayList<>();
                String where = c.where(m, args);
                String sql = "SELECT COUNT(*) FROM " + c.from(m) + " WHERE " + where;
                assertEquals(sql.chars().filter(ch -> ch == '?').count(), args.size(), k[0] + " " + k[1] + ": placeholders and arguments differ");
            }
        }
    }

    @Test
    void unknownNumbersAndParametersAreRefused() {
        InsightCatalog c = cat(SUPER, NONE);
        assertThrows(IllegalArgumentException.class, () -> c.metric("u.drop_table", ""));
        assertThrows(IllegalArgumentException.class, () -> c.metric("u.cat", "HACKER"));
        assertThrows(IllegalArgumentException.class, () -> c.metric("u.status", "active' OR '1'='1"));
        assertThrows(IllegalArgumentException.class, () -> c.metric("g.feature", "x"));
        assertThrows(IllegalArgumentException.class, () -> c.metric("dm.status", "LOST"));
        assertThrows(RuntimeException.class, () -> c.metric("d.sales", "1 OR 1=1"));
        assertThrows(IllegalArgumentException.class, () -> InsightsService.filters("2026-12-10", "2026-12-01", null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> InsightsService.filters(null, null, "2999-01-01", null, null, null));
        assertThrows(IllegalArgumentException.class, () -> InsightsService.filters(null, null, null, null, "ROOT", null));
    }

    @Test
    void sortOnlyFromTheColumnList() {
        var b = InsightCatalog.base("users");
        String o = InsightsService.order(b, "u.password; DROP TABLE users", "desc");
        assertFalse(o.contains("password"));
        assertTrue(o.contains("insight_ts(u.created_at)"));
        assertTrue(InsightsService.order(b, "email", "asc").startsWith(" ORDER BY u.email ASC"));
    }

    @Test
    void personalDetailsAreMasked() {
        assertEquals("98xxxxx210", Mask.mobile("9812345210"));
        assertEquals("98xxxxx210", Mask.mobile("+91 98123 45210"));
        assertEquals("dxxx@example.com", Mask.email("dileep@example.com"));
        assertEquals("A. S.", Mask.name("Asha Sharma", false));
        assertEquals("Asha Sharma", Mask.name("Asha Sharma", true));
        assertEquals("10.20.x.x", Mask.ip("10.20.30.40"));
        assertEquals("\"'=HYPERLINK(1)\"", InsightsService.csv("=HYPERLINK(1)"));
    }

    @Test
    void scopeDecidesWhoseRows() {
        InsightScope inst = new InsightScope("INSTITUTE", "(u.institution_id = ? AND u.role_code IN ('INSTITUTE','FACILITATOR','STUDENT'))", List.of(2L), false, List.of(2L), false, 10L);
        List<Object> args = new ArrayList<>();
        assertEquals("t.institute_id IN (?)", inst.institutes("t.institute_id", args));
        assertEquals(List.of(2L), args);
        // Platform-only numbers (distributors, demos, the data feed) are closed to institute logins.
        InsightCatalog c = cat(inst, NONE);
        assertTrue(c.where(c.metric("dm.all", ""), new ArrayList<>()).contains("FALSE"));
        assertTrue(c.where(c.metric("d.sales", "5"), new ArrayList<>()).contains("FALSE"));
        // An Employee sees only the demos assigned to them.
        InsightScope staff = new InsightScope("STAFF", "u.role_code NOT IN ('INSTITUTE','FACILITATOR','STUDENT')", List.of(), false, List.of(), true, 7L);
        List<Object> a2 = new ArrayList<>();
        assertTrue(cat(staff, NONE).where(cat(staff, NONE).metric("dm.all", ""), a2).contains("t.assigned_to = ?"));
        assertEquals(7L, a2.get(0));
        // Super Admin sees every demo.
        assertFalse(cat(SUPER, NONE).where(cat(SUPER, NONE).metric("dm.all", ""), new ArrayList<>()).contains("assigned_to = ?"));
    }

    @Test
    void sectionsOfNumbers() {
        assertEquals("users", InsightsService.sectionOf("u.total"));
        assertEquals("risks", InsightsService.sectionOf("acc_locked"));
        assertEquals("support", InsightsService.sectionOf("f.rated"));
        assertEquals("usage", InsightsService.sectionOf("t.sent"));
        assertEquals("sales", InsightsService.sectionOf("dm.upcoming"));
    }
}
