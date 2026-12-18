package com.traderakshak.config;

import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The security policy for the public website at /site.
 *
 * The website is one self-contained HTML file with its script inline, so the app's normal
 * policy (script-src 'self') would block it. Rather than allow every inline script, this adds
 * the SHA-256 hash of each inline script in the shipped file, read once at start-up: only that
 * exact script runs, and editing the website changes the hash on the next build by itself.
 */
public final class SitePagePolicy {

    /** Where the build puts the website (pom.xml, copy-angular-build). */
    public static final String CLASSPATH_FILE = "static/site/TradeRakshak_Website.html";

    private static final Pattern SCRIPT = Pattern.compile("<script(\\s[^>]*)?>(.*?)</script>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SCRIPT_SRC = Pattern.compile("(script-src)([^;]*)");

    private final List<String> hashes;

    SitePagePolicy(List<String> hashes) { this.hashes = List.copyOf(hashes); }

    /** Reads the shipped website; no file (a build without it) means no extra hashes. */
    public static SitePagePolicy fromClasspath() {
        ClassPathResource r = new ClassPathResource(CLASSPATH_FILE);
        if (!r.exists()) return new SitePagePolicy(List.of());
        try (InputStream in = r.getInputStream()) {
            return fromHtml(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new SitePagePolicy(List.of());
        }
    }

    /** One hash per inline script that a browser would run (data blocks such as JSON-LD are skipped). */
    public static SitePagePolicy fromHtml(String html) {
        List<String> out = new ArrayList<>();
        Matcher m = SCRIPT.matcher(html);
        while (m.find()) {
            String attrs = m.group(1) == null ? "" : m.group(1).toLowerCase();
            if (attrs.contains(" src=")) continue;
            if (attrs.contains("type=") && !attrs.matches(".*type=\"(text/javascript|module)\".*")) continue;
            out.add("'sha256-" + sha256(m.group(2)) + "'");
        }
        return new SitePagePolicy(out);
    }

    public static boolean isSitePath(String uri) {
        return uri != null && (uri.equals("/site") || uri.startsWith("/site/"));
    }

    public List<String> hashes() { return hashes; }

    /** The app's policy with the website's script hashes added to script-src. */
    public String policyFor(String base) {
        if (hashes.isEmpty()) return base;
        String add = " " + String.join(" ", hashes);
        Matcher m = SCRIPT_SRC.matcher(base);
        if (m.find()) return base.substring(0, m.end()) + add + base.substring(m.end());
        return base + "; script-src 'self'" + add;
    }

    static String sha256(String s) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
