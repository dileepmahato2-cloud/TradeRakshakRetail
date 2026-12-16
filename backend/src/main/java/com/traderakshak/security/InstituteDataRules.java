package com.traderakshak.security;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** {@code access/institute-data.txt}: the addresses an institute-scope login may call, and which of them show prices. */
@Component
public class InstituteDataRules {

    public static final String FILE = "access/institute-data.txt";

    /** @param screen null when the address returns no market data; else the name logged in data_use_log */
    public record Entry(String method, String pattern, String screen) {
        boolean matches(String m, String address) {
            return (method.equals("*") || method.equals(m))
                && (pattern.equals(address) || (pattern.contains("**") && MATCHER.match(pattern, address)));
        }
        public boolean lagged() { return screen != null; }
    }

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private final List<Entry> entries;
    private final Map<String, Optional<Entry>> found = new ConcurrentHashMap<>();

    public InstituteDataRules() {
        try (var in = new ClassPathResource(FILE).getInputStream()) {
            entries = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Entry> parse(String text) {
        List<Entry> out = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            if (p.length < 3) throw new IllegalStateException(FILE + ": incomplete line: " + line);
            if (p[2].equals("none") && p.length == 3) out.add(new Entry(p[0], p[1], null));
            else if (p[2].equals("lagged") && p.length == 4) out.add(new Entry(p[0], p[1], p[3]));
            else throw new IllegalStateException(FILE + ": expected 'none' or 'lagged <screen>': " + line);
        }
        return List.copyOf(out);
    }

    public Optional<Entry> find(String method, String address) {
        return found.computeIfAbsent(method + ' ' + address,
            k -> entries.stream().filter(e -> e.matches(method, address)).findFirst());
    }

    public List<Entry> all() { return entries; }
}
