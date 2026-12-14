package com.traderakshak.security;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** {@code access/endpoints.txt}: which permission each server address needs. */
@Component
public class EndpointRules {

    public static final String FILE = "access/endpoints.txt";

    /**
     * @param needs every entry is required; inside an entry any one of the permissions will do.
     *              Empty: any login, or none at all when {@code open}.
     */
    public record Rule(String method, String pattern, boolean open, List<List<String>> needs) {

        boolean matches(String m, String address) {
            return (method.equals("*") || method.equals(m))
                && (pattern.equals(address) || (wide() && MATCHER.match(pattern, address)));
        }

        boolean wide() { return pattern.contains("**"); }

        public String text() {
            return String.join(" ", needs.stream().map(any -> String.join("|", any)).toList());
        }
    }

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private final List<Rule> rules;
    private final Map<String, Optional<Rule>> found = new ConcurrentHashMap<>();

    public EndpointRules() {
        try (var in = new ClassPathResource(FILE).getInputStream()) {
            rules = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Rule> parse(String text) {
        List<Rule> out = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            if (p.length < 3) throw new IllegalStateException(FILE + ": incomplete line: " + line);
            boolean open = p[2].equals("public"), login = p[2].equals("signed_in");
            out.add(new Rule(p[0], p[1], open, open || login ? List.of()
                : Arrays.stream(p, 2, p.length).map(x -> List.of(x.split("\\|"))).toList()));
        }
        return List.copyOf(out);
    }

    /** @param address the address as the controller declares it, with {@code {id}} and the like left in. */
    public Optional<Rule> find(String method, String address) {
        return found.computeIfAbsent(method + ' ' + address,
            k -> rules.stream().filter(r -> r.matches(method, address)).findFirst());
    }

    List<Rule> all() { return rules; }
}
