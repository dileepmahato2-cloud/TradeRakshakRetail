package com.traderakshak.config;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The public website at /site runs only its own inline script; every other page keeps the strict policy. */
class SitePagePolicyTest {

    private static final String WEBSITE = "../website/TradeRakshak_Website.html";

    @Test
    void theShippedWebsiteHasOneRunnableScriptAndItsHashIsAllowed() throws Exception {
        Path file = Path.of(WEBSITE);
        assertThat(file).as("the website file the build copies into static/site").exists();
        String html = Files.readString(file, StandardCharsets.UTF_8);

        SitePagePolicy p = SitePagePolicy.fromHtml(html);
        // The JSON-LD block is data, not a script, so only the page script is hashed.
        assertThat(p.hashes()).hasSize(1);
        assertThat(html).as("inline event handlers would need 'unsafe-inline'").doesNotContainPattern("\\son[a-z]+=\"");

        String policy = p.policyFor(AppProperties.Security.DEFAULT_CSP);
        assertThat(policy).contains("script-src 'self' " + p.hashes().get(0) + ";");
        assertThat(policy).doesNotContain("unsafe-inline' https://fonts.googleapis.com; script")
                          .doesNotContain("script-src 'self' 'unsafe-inline'");
        assertThat(policy.replace(" " + p.hashes().get(0), "")).isEqualTo(AppProperties.Security.DEFAULT_CSP);
    }

    @Test
    void hashMatchesTheScriptTextExactly() {
        SitePagePolicy p = SitePagePolicy.fromHtml("<script type=\"application/ld+json\">{}</script><script>alert(1)</script><script src=\"/x.js\"></script>");
        assertThat(p.hashes()).containsExactly("'sha256-" + SitePagePolicy.sha256("alert(1)") + "'");
        // Known SHA-256 of "alert(1)", so the encoding is the one browsers use.
        assertThat(SitePagePolicy.sha256("alert(1)")).isEqualTo("bhHHL3z2vDgxUt0W3dWQOrprscmda2Y5pLsLg4GF+pI=");
    }

    @Test
    void onlyTheSitePathGetsTheExtraHash() {
        assertThat(SitePagePolicy.isSitePath("/site")).isTrue();
        assertThat(SitePagePolicy.isSitePath("/site/TradeRakshak_Website.html")).isTrue();
        assertThat(SitePagePolicy.isSitePath("/sitemap")).isFalse();
        assertThat(SitePagePolicy.isSitePath("/login")).isFalse();
        assertThat(SitePagePolicy.isSitePath("/")).isFalse();
        assertThat(new SitePagePolicy(java.util.List.of()).policyFor("x")).isEqualTo("x");
    }
}
