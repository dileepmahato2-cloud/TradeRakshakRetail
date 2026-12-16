package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.AppConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Runs the Strategy Builder's engine: the TypeScript of tools/strategy-builder/src/core and src/engine,
 * built into resources/strategy-builder/engine.mjs, as a Node process that lives for one job.
 *
 * <p>The process is given its request and its prices on standard input and answers on standard output.
 * It gets no database address, no login and none of this server's environment, and at most
 * {@code sb.engine.memory_mb} of memory, so a heavy job ends itself instead of this application.
 */
@Component @RequiredArgsConstructor @Slf4j
public class SbEngine {

    /** Writes the price lines that follow the request. */
    @FunctionalInterface
    public interface Prices { void writeTo(Writer out) throws IOException; }

    /** Someone cancelled the job. */
    public static class Cancelled extends RuntimeException {}

    static final int CHECK_SECONDS = 20;

    private final AppConfigService settings;
    private final ObjectMapper mapper;

    /** Checks come from people saving and looking; jobs come one at a time from the worker. */
    private final Semaphore checks = new Semaphore(2, true);
    private volatile Path script;
    private volatile String version;

    /** Names the exact engine a result was made with. */
    public String version() { script(); return version; }

    private synchronized Path script() {
        if (script != null && Files.exists(script)) return script;
        try (InputStream in = new ClassPathResource("strategy-builder/engine.mjs").getInputStream()) {
            byte[] code = in.readAllBytes();
            version = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code)).substring(0, 12);
            Path f = Files.createTempFile("traderakshak-engine-", ".mjs");
            f.toFile().deleteOnExit();
            Files.write(f, code);
            return script = f;
        } catch (Exception e) {
            throw new IllegalStateException("The Strategy Builder engine is missing from this build", e);
        }
    }

    /** A quick question without prices: the catalogue, or a check of a definition. */
    public JsonNode ask(Map<String, Object> request) {
        boolean mine = false;
        try {
            mine = checks.tryAcquire(CHECK_SECONDS, TimeUnit.SECONDS);
            if (!mine) throw new SbException(503, "The server is busy. Try again in a moment.");
            return run(request, out -> {}, p -> {}, () -> false, CHECK_SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SbException(503, "The server is stopping.");
        } finally {
            if (mine) checks.release();
        }
    }

    /** A job with prices. Blocks until it is done; throws {@link Cancelled} when {@code cancelled} says so. */
    public JsonNode job(Map<String, Object> request, Prices prices, IntConsumer progress, BooleanSupplier cancelled) {
        return run(request, prices, progress, cancelled, Math.max(1, settings.getInt("sb.engine.timeout_minutes", 15)) * 60L);
    }

    private JsonNode run(Map<String, Object> request, Prices prices, IntConsumer progress, BooleanSupplier cancelled, long seconds) {
        Process p = start();
        AtomicReference<String> stopped = new AtomicReference<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        daemon("sb-engine-watch", () -> {
            while (p.isAlive()) {
                if (cancelled.getAsBoolean()) stopped.set("cancelled");
                else if (System.nanoTime() > deadline) stopped.set("timeout");
                if (stopped.get() != null) { p.destroyForcibly(); return; }
                try { Thread.sleep(300); } catch (InterruptedException e) { return; }
            }
        });
        StringBuffer errors = new StringBuffer();
        Thread errorReader = daemon("sb-engine-errors", () -> {
            try (BufferedReader r = p.errorReader(StandardCharsets.UTF_8)) {
                for (String line; (line = r.readLine()) != null; ) if (errors.length() < 4000) errors.append(line).append('\n');
            } catch (IOException ignored) { /* the process ended */ }
        });

        JsonNode ok = null;
        String failure = null;
        try {
            try (Writer out = p.outputWriter(StandardCharsets.UTF_8)) {
                out.write(mapper.writeValueAsString(request));
                out.write('\n');
                prices.writeTo(out);
            } catch (IOException e) {
                log.debug("[StrategyBuilder] Engine stopped reading: {}", e.getMessage());     // the reason is read below
            }
            try (BufferedReader in = p.inputReader(StandardCharsets.UTF_8)) {
                for (String line; (line = in.readLine()) != null; ) {
                    JsonNode x = mapper.readTree(line);
                    if (x.has("progress")) progress.accept(x.get("progress").asInt());
                    else if (x.has("error")) failure = x.get("error").asText();
                    else if (x.has("ok")) ok = x.get("ok");
                }
            }
            p.waitFor(5, TimeUnit.SECONDS);
            errorReader.join(1000);
        } catch (IOException e) {
            failure = failure == null ? "The calculation stopped unexpectedly." : failure;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SbException(503, "The server is stopping.");
        } finally {
            p.destroyForcibly();
        }
        if ("cancelled".equals(stopped.get())) throw new Cancelled();
        if ("timeout".equals(stopped.get())) throw new SbException(503, "The calculation took longer than the allowed " + seconds / 60 + " minutes and was stopped. Try fewer stocks, a shorter period or fewer combinations.");
        if (ok != null) return ok;
        if (errors.indexOf("heap out of memory") >= 0) throw new SbException(503, "The calculation needed more memory than it may use. Try fewer stocks or a shorter period.");
        if (failure == null || errors.length() > 0) log.warn("[StrategyBuilder] Engine failed: {} {}", failure, errors);
        throw new SbException(500, failure == null ? "The calculation stopped unexpectedly." : failure);
    }

    private Process start() {
        String node = settings.getString("sb.engine.node_path", "node");
        ProcessBuilder b = new ProcessBuilder(List.of(node == null || node.isBlank() ? "node" : node.trim(),
            "--max-old-space-size=" + Math.max(128, settings.getInt("sb.engine.memory_mb", 384)), script().toString()));
        // Only what the operating system needs to start a program: this server's environment holds passwords.
        Map<String, String> env = b.environment();
        env.keySet().removeIf(k -> !List.of("PATH", "SYSTEMROOT", "TEMP", "TMP", "HOME", "LANG").contains(k.toUpperCase()));
        try {
            return b.start();
        } catch (IOException e) {
            log.error("[StrategyBuilder] Node.js could not be started ({}). Install Node 20 or set sb.engine.node_path. {}", node, e.getMessage());
            throw new SbException(503, "The calculation engine is not available on this server: Node.js was not found. Drafts can still be saved. Please tell your administrator.");
        }
    }

    private static Thread daemon(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
        return t;
    }
}
