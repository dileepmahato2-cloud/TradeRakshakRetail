package com.traderakshak.service.chart;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The drawing tools are declared twice: the screen offers them from DRAW_TOOLS in chart-tools.ts,
 * and the server decides what it will store from {@link ChartSavedService#SHAPES}. The two must
 * agree on the name AND on how many points the tool is made of.
 *
 * <p>Disagreeing is not a loud failure either way round. A tool the screen offers but the server
 * does not know is refused only once the reader has drawn it - the message says the tool does not
 * exist, after the work. A point count that differs means every drawing of that tool is refused
 * with "needs N points" while the screen believes it sent the right number.
 */
class DrawingToolContractTest {

    private static final Path TOOLS = Path.of("../frontend/src/app/features/chart/chart-tools.ts");

    /** Every tool the screen offers: type -> how many points, read from DRAW_TOOLS. */
    private static Map<String, Integer> offered() throws Exception {
        String src = Files.readString(TOOLS);
        int from = src.indexOf("DRAW_TOOLS");
        assertTrue(from >= 0, "DRAW_TOOLS is no longer in " + TOOLS + ": this test needs rewriting.");
        int to = src.indexOf("];", from);
        assertTrue(to > from, "DRAW_TOOLS is not a closed list in " + TOOLS);
        Map<String, Integer> out = new LinkedHashMap<>();
        Matcher m = Pattern.compile("type:\\s*'([a-z]+)'[^}]*?points:\\s*(\\d+)").matcher(src.substring(from, to));
        while (m.find()) out.put(m.group(1), Integer.parseInt(m.group(2)));
        return out;
    }

    @Test
    void theScreenAndTheServerOfferTheSameTools() throws Exception {
        assertEquals(offered().keySet(), ChartSavedService.SHAPES.keySet(),
            "DRAW_TOOLS in chart-tools.ts and ChartSavedService.SHAPES list different drawing tools. "
                + "A tool only the screen offers is refused after the reader has drawn it.");
    }

    @Test
    void everyToolAgreesOnItsPointCount() throws Exception {
        Map<String, Integer> screen = offered();
        for (Map.Entry<String, Integer> e : screen.entrySet()) {
            Integer server = ChartSavedService.SHAPES.get(e.getKey());
            if (server == null) continue;   // the test above reports a missing tool
            assertEquals(e.getValue(), server,
                "The \"" + e.getKey() + "\" tool is drawn with " + e.getValue() + " point(s) on the screen "
                    + "but stored as " + server + " on the server, so every one of them is refused.");
        }
    }

    @Test
    void theListIsNotEmpty() throws Exception {
        assertFalse(offered().isEmpty(), "No drawing tools were read from " + TOOLS + " - the pattern no longer matches.");
        assertTrue(offered().size() >= 6, "Fewer tools than the screen used to offer: something was removed.");
    }
}
