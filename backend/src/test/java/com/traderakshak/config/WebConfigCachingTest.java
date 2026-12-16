package com.traderakshak.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * How the embedded Angular build is cached. Fixtures live in src/test/resources/static, which
 * comes first on the test classpath, so this does not depend on a frontend build being present.
 *
 * <p>What has to hold for a deploy to reach users: hashed bundles may be cached for good,
 * index.html must be revalidated every time, and a chunk the build no longer has is a 404 -
 * never index.html under the chunk's name and a year-long cache header.
 */
class WebConfigCachingTest {

    @Configuration
    @EnableWebMvc
    @Import(WebConfig.class)
    static class Mvc {
        // Only static files are served here, so the permission check has nothing to ask.
        @org.springframework.context.annotation.Bean
        com.traderakshak.security.PermissionInterceptor permissions() {
            return new com.traderakshak.security.PermissionInterceptor(new com.traderakshak.security.EndpointRules(), null, null);
        }

        @org.springframework.context.annotation.Bean
        com.traderakshak.security.DataViewInterceptor dataView() {
            return new com.traderakshak.security.DataViewInterceptor(new com.traderakshak.security.InstituteDataRules(), null);
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        AnnotationConfigWebApplicationContext ctx = new AnnotationConfigWebApplicationContext();
        ctx.register(Mvc.class);
        ctx.setServletContext(new MockServletContext());
        ctx.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(ctx).build();
    }

    @Test
    void hashedBundleIsCachedForAYear() throws Exception {
        mvc.perform(get("/main-TESTHASH.js"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("test bundle")))
            .andExpect(header().string("Cache-Control", containsString("max-age=31536000")))
            .andExpect(header().string("Cache-Control", containsString("immutable")));
    }

    @Test
    void missingChunkIs404NotIndexHtml() throws Exception {
        mvc.perform(get("/chunk-GONE1234.js")).andExpect(status().isNotFound());
    }

    @Test
    void angularRouteServesIndexHtmlAndIsRevalidated() throws Exception {
        mvc.perform(get("/stock-tracker"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("test index")))
            .andExpect(header().string("Cache-Control", "no-cache"));
    }

    @Test
    void indexHtmlIsRevalidated() throws Exception {
        mvc.perform(get("/index.html"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-cache"));
    }
}
