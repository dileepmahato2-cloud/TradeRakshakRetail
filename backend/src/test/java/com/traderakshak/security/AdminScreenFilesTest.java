package com.traderakshak.security;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** access/admin-screens.txt names exactly the screens that only administrators can open. */
class AdminScreenFilesTest {

    private static final Path APP = Path.of("../frontend/src/app");

    /** Modules of which V82 and later say that only administrators may have them. */
    private static Set<String> adminModules() throws Exception {
        Set<String> out = new HashSet<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/db/migration/postgresql"))) {
            for (Path p : files.filter(f -> f.getFileName().toString().matches("V(8[2-9]|9\\d|\\d{3,})_.*")).toList()) {
                String sql = Files.readString(p);
                for (String r : List.of("\\('([a-z_]+)',\\s+'[^']+',\\s+TRUE,\\s*\\d+,\\s*'[a-z,]+'\\)", "\\('([a-z_]+)\\.\\w+',\\s*'\\w+',\\s*'[^']+',\\s*'\\w+',\\s*TRUE")) {
                    Matcher m = Pattern.compile(r).matcher(sql);
                    while (m.find()) out.add(m.group(1));
                }
            }
        }
        return out;
    }

    @Test
    void theListMatchesTheRoutes() throws Exception {
        Set<String> adminOnly = adminModules(), admin = new TreeSet<>(), open = new TreeSet<>();
        assertTrue(adminOnly.contains("stock_upload"));
        String routes = Files.readString(APP.resolve("app.routes.ts"));
        Matcher m = Pattern.compile("import\\('\\./(features/[^']+)'\\)").matcher(routes);
        int from = 0;
        while (m.find()) {
            String before = routes.substring(from, m.start());
            from = m.end();
            if (before.matches("(?s).*path: '(login|register|book-demo|change-password|verify/:token)'.*")) continue;
            Matcher p = Pattern.compile("perm: '([^']*)'").matcher(before);
            String perm = null;
            while (p.find()) perm = p.group(1);
            Matcher s = Pattern.compile("selector:\\s*'([^']+)'").matcher(Files.readString(APP.resolve(m.group(1) + ".ts")));
            assertTrue(s.find());
            // No perm: the route guard lets administrators through only.
            boolean forAdmins = perm == null || !perm.isEmpty() && adminOnly.contains(perm.split("\\.")[0]);
            (forAdmins ? admin : open).add(s.group(1));
        }
        admin.removeAll(open);
        assertEquals(admin, new TreeSet<>(AdminScreenFiles.components()));
    }
}
