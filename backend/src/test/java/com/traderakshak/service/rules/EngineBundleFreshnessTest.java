package com.traderakshak.service.rules;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rule engine is written once in TypeScript and shipped as three built bundles: engine.mjs for
 * the server, strategy-builder.js for the Scanner's screen and rule-worker.js for the Web Worker.
 * Nothing in the Maven build rebuilds them, so a change to the source that is not rebuilt ships a
 * jar whose server evaluates yesterday's rules while its browser offers today's filters.
 *
 * <p>That is not a loud failure. A name the catalogue publishes but the evaluator does not know
 * evaluates to zero, so the scan returns "no stocks matched" and looks like an ordinary quiet day.
 * On 2026-12-21 the server bundle was two Ichimoku outputs behind for exactly this reason, and
 * nothing caught it.
 *
 * <p>Checked by content rather than by file date on purpose: a clone or a CI checkout gives every
 * file the same timestamp, so a date comparison would pass or fail by accident.
 */
class EngineBundleFreshnessTest {

    private static final Path CATALOGUE = Path.of("../tools/strategy-builder/src/core/indicators.ts");
    private static final Path SERVER_BUNDLE = Path.of("src/main/resources/strategy-builder/engine.mjs");
    private static final Path BROWSER_BUNDLE = Path.of("../frontend/src/assets/strategy-builder/strategy-builder.js");
    private static final Path WORKER_BUNDLE = Path.of("../frontend/src/assets/strategy-builder/rule-worker.js");

    /** Every output name the catalogue publishes, e.g. cloudTop from O('cloudTop', 'Cloud top'). */
    private static Set<String> publishedOutputs() throws Exception {
        String src = Files.readString(CATALOGUE);
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("\\bO\\('([A-Za-z][A-Za-z0-9_]*)'").matcher(src);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** Every indicator id the catalogue publishes, e.g. ICHIMOKU from def('ICHIMOKU', ...). */
    private static Set<String> publishedIds() throws Exception {
        String src = Files.readString(CATALOGUE);
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("\\bdef\\('([A-Z][A-Z0-9_]*)'").matcher(src);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    private static void assertBundleKnows(Path bundle, Set<String> names, String what) throws Exception {
        assertTrue(Files.exists(bundle), bundle + " is missing. Run: npm run build:embed && npm run build:server");
        String built = Files.readString(bundle);
        List<String> missing = new ArrayList<>();
        for (String n : names) if (!built.contains("\"" + n + "\"") && !built.contains("'" + n + "'")) missing.add(n);
        assertEquals(List.of(), missing,
            bundle.getFileName() + " does not know these " + what + ", so they would silently evaluate to nothing."
                + " Rebuild it:  cd tools/strategy-builder && npm run build:embed && npm run build:server"
                + "  then copy dist-embed/script/*.js and dist-embed/worker/*.js into"
                + " frontend/src/assets/strategy-builder/. Missing: " + missing);
    }

    @Test
    void theCatalogueIsNotEmpty() throws Exception {
        assertFalse(publishedIds().isEmpty(), "no indicators were read from " + CATALOGUE + "; has it moved?");
        assertFalse(publishedOutputs().isEmpty(), "no outputs were read from " + CATALOGUE);
    }

    @Test
    void theServerBundleKnowsEveryIndicatorTheCataloguePublishes() throws Exception {
        assertBundleKnows(SERVER_BUNDLE, publishedIds(), "indicators");
    }

    @Test
    void theServerBundleKnowsEveryOutputTheCataloguePublishes() throws Exception {
        assertBundleKnows(SERVER_BUNDLE, publishedOutputs(), "outputs");
    }

    @Test
    void theBrowserBundleKnowsEveryIndicatorTheCataloguePublishes() throws Exception {
        assertBundleKnows(BROWSER_BUNDLE, publishedIds(), "indicators");
    }

    @Test
    void theWorkerBundleKnowsEveryIndicatorTheCataloguePublishes() throws Exception {
        assertBundleKnows(WORKER_BUNDLE, publishedIds(), "indicators");
    }
}
