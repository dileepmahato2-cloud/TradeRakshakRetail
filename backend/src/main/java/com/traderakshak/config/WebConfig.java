package com.traderakshak.config;

// =============================================================================
// WebConfig — TradeRakshak™ v11.5 (No-Docker Edition)
//
// Configures Spring MVC for single-JAR deployment:
//   1. All /api/** requests go to Spring REST controllers
//   2. All other GET requests (Angular routes) serve index.html from static/
//      so Angular router can handle client-side navigation
//   3. Static assets (*.js, *.css, assets/) served directly from classpath
//
// This replaces the Nginx reverse proxy used in the Docker edition.
// =============================================================================

import com.traderakshak.security.PermissionInterceptor;
import lombok.RequiredArgsConstructor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;
import org.springframework.web.method.HandlerTypePredicate;

import org.springframework.http.CacheControl;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final PermissionInterceptor permissions;
    private final com.traderakshak.security.DataViewInterceptor dataView;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(permissions);
        registry.addInterceptor(dataView);   // after the permission check: institute requests read the 30-day view
    }

    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        configurer.addPathPrefix("/api",
            HandlerTypePredicate.forAnnotation(RestController.class));
    }

    /** The public website: /site and /site/ show the one-file site the build copies into static/site (SitePagePolicy). */
    @Override
    public void addViewControllers(org.springframework.web.servlet.config.annotation.ViewControllerRegistry registry) {
        registry.addViewController("/site").setViewName("forward:/site/TradeRakshak_Website.html");
        registry.addViewController("/site/").setViewName("forward:/site/TradeRakshak_Website.html");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Angular's build output at the root - main-*.js, polyfills-*.js, chunk-*.js, styles-*.css -
        // is content-hashed (outputHashing: all): the name changes whenever the content does, so a
        // browser may keep each file for a year without asking again.
        //
        // No SPA fallback here, deliberately. A chunk that no longer exists must be a 404, not
        // index.html: served as JavaScript that is a MIME error and a blank page, and with this
        // handler's cache header it would have been cached as the chunk for a year.
        registry.addResourceHandler("/*.js", "/*.css")
            .addResourceLocations("classpath:/static/")
            .setCacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable())
            .resourceChain(true)
            .addResolver(new PathResourceResolver());

        // Everything else: index.html, Angular routes (which resolve to index.html) and assets/.
        // no-cache means "revalidate before use", not "do not store": the browser keeps its copy
        // and gets a 304 while it is current. index.html is the file that names the hashed
        // bundles, so it must never be served stale - a stale one after a deploy points at
        // chunks the new build no longer has.
        registry.addResourceHandler("/**")
            .addResourceLocations("classpath:/static/")
            .setCacheControl(CacheControl.noCache())
            .resourceChain(true)
            .addResolver(new AngularSpaResourceResolver());
    }

    /**
     * SPA Resource Resolver: if a file is not found in /static/,
     * serve index.html instead. This enables Angular client-side routing.
     * e.g. /dashboard, /stock-ranking, /strategy-builder etc.
     * all serve index.html, then Angular router handles the route.
     */
    static class AngularSpaResourceResolver extends PathResourceResolver {
        @Override
        protected Resource getResource(String resourcePath, Resource location) throws IOException {
            Resource resource = location.createRelative(resourcePath);
            if (resource.exists() && resource.isReadable()) {
                return resource;
            }
            // Fall back to index.html for Angular SPA routing
            Resource indexHtml = new ClassPathResource("/static/index.html");
            return indexHtml.exists() ? indexHtml : null;
        }
    }
}
