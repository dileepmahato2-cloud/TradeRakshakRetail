package com.traderakshak;

// =============================================================================
// TradeRakshak™ v11.4 — Spring Boot Application Entry Point
// Rules: R1-Scope R2-NoDelete R3-Consent R4-SEBI R5-Docker
//        R6-Security R7-Performance R8-Testing R9-Queries R10-MobileAPI
//        R11-Comments R12-NoTempFiles R13-ProgressDialogs
//        R14-FreeAPIFirst R15-ExactErrors
// =============================================================================

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.lang.reflect.Field;

@SpringBootApplication
@EnableCaching
@EnableAsync
@EnableScheduling
@ConfigurationPropertiesScan
@Slf4j
public class TradeRakshakApplication {

    public static void main(String[] args) {
        forceTcpSelectorPipeOnWindows();
        var env = SpringApplication.run(TradeRakshakApplication.class, args).getEnvironment();
        // The port and profile actually in use: a server runs its own port with the API docs off.
        String port = env.getProperty("local.server.port", env.getProperty("server.port", "8080"));
        boolean docs = env.getProperty("springdoc.swagger-ui.enabled", Boolean.class, false);
        log.info("=================================================================");
        log.info("  TradeRakshak™ v11.5 — started on port {} (profile: {})", port, String.join(",", env.getActiveProfiles()));
        log.info("  Health     : http://localhost:{}/api/actuator/health", port);
        if (docs) log.info("  Swagger UI : http://localhost:{}/api/swagger-ui.html", port);
        else log.info("  API docs   : off (set API_DOCS=true to turn them on)");
        long heapMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        log.info("  Memory     : {} MB heap{}", heapMb, System.getenv("SERVER_MAX_CONNECTIONS") != null ? " (sized by start-server.sh)" : "");
        // A bare `java -jar traderakshak.jar` on the 2 GB server gets ~512 MB and none of the sizing in
        // start-server.sh (connections, pool, threads); the daily-bars load ran out of memory that way.
        if (System.getProperty("os.name", "").toLowerCase().contains("linux") && System.getenv("SERVER_MAX_CONNECTIONS") == null)
            log.warn("  [!!] Started without start-server.sh ({} MB heap, default limits). Restart with: bash restart-server.sh", heapMb);
        log.info("=================================================================");
    }

    private static void forceTcpSelectorPipeOnWindows() {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return;
        }
        try {
            Field field = Class.forName("sun.nio.ch.PipeImpl").getDeclaredField("noUnixDomainSockets");
            field.setAccessible(true);
            field.setBoolean(null, true);
        } catch (Throwable ex) {
            log.debug("Java selector pipe fallback was not changed: {}", ex.toString());
        }
    }
}
