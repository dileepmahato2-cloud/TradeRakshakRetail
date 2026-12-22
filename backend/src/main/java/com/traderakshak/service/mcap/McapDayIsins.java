package com.traderakshak.service.mcap;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipInputStream;

/**
 * The ISIN of each NSE symbol as it was on one trading day, from that day's public NSE bhavcopy.
 *
 * <p>The market-cap file gives only symbols, and the stock master knows only today's. A company renamed since
 * (HEG is now HEGAM, ICICIPRULI is now ICICILIFE, same ISINs) or no longer listed was therefore left out of
 * older days, and enough of them took July 2026 under the 99.5% coverage limit. Asked for only when a day has
 * a symbol the master does not know.
 */
@Slf4j
@Component
public class McapDayIsins {

    /** Overridable in tests so they never reach NSE. */
    String base = "https://nsearchives.nseindia.com/content/cm/";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
        .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** Symbol to ISIN on {@code day}; empty when NSE does not give the file, so the day is judged as before. */
    public Map<String, String> of(LocalDate day) {
        String name = "BhavCopy_NSE_CM_0_0_0_" + day.format(DateTimeFormatter.BASIC_ISO_DATE) + "_F_0000.csv.zip";
        try {
            HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(URI.create(base + name)).timeout(Duration.ofSeconds(60))
                .header("User-Agent", "TradeRakshak market-cap loader").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() != 200) throw new IOException("NSE answered HTTP " + r.statusCode());
            try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(r.body()))) {
                if (z.getNextEntry() == null) throw new IOException("the file is not a zip");
                return parse(z.readAllBytes(), day);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            log.warn("market cap: ISINs of {} not read from {}: {}", day, name, e.getMessage());
        }
        return Map.of();
    }

    /** Rows of another date are refused: a wrong day's ISIN must never be used. */
    static Map<String, String> parse(byte[] csv, LocalDate day) {
        List<List<String>> rows = McapFiles.csv(csv);
        Map<String, String> out = new HashMap<>();
        if (rows.isEmpty()) return out;
        Map<String, Integer> h = McapFiles.header(rows.get(0));
        Integer date = h.get("traddt"), isin = h.get("isin"), sym = h.get("tckrsymb");
        if (date == null || isin == null || sym == null) throw new IllegalArgumentException("columns TradDt, ISIN and TckrSymb not found");
        int need = Math.max(date, Math.max(isin, sym));
        for (List<String> r : rows.subList(1, rows.size())) {
            if (r.size() <= need || !day.toString().equals(r.get(date).trim())) continue;
            String s = r.get(sym).trim().toUpperCase(Locale.ROOT), i = r.get(isin).trim().toUpperCase(Locale.ROOT);
            // Equity shares only (INE...): a symbol can also carry a bond or a rights entitlement.
            if (s.isEmpty() || !i.matches("INE[A-Z0-9]{4}01[A-Z0-9]{3}")) continue;
            out.putIfAbsent(s, i);
        }
        return out;
    }
}
