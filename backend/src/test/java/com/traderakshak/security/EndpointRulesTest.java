package com.traderakshak.security;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.StaticWebApplicationContext;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Every server address has a line in access/endpoints.txt, and every line still means something. */
class EndpointRulesTest {

    private static final Path V82 = Path.of("src/main/resources/db/migration/postgresql/V82__roles_and_permissions.sql");

    record Endpoint(String method, String address) {}

    /** Reads the mappings the way Spring does, with the /api prefix WebConfig adds, but without starting anything. */
    private static class Mapping extends RequestMappingHandlerMapping {
        RequestMappingInfo of(Method m, Class<?> type) { return getMappingForMethod(m, type); }
    }

    static List<Endpoint> endpoints() throws Exception {
        Mapping mapping = new Mapping();
        mapping.setApplicationContext(new StaticWebApplicationContext());
        mapping.setPathPrefixes(Map.of("/api", HandlerTypePredicate.forAnnotation(RestController.class)));
        mapping.afterPropertiesSet();
        var scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Endpoint> out = new ArrayList<>();
        for (var bean : scan.findCandidateComponents("com.traderakshak")) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            for (Method m : ReflectionUtils.getDeclaredMethods(type)) {
                RequestMappingInfo info = mapping.of(m, type);
                if (info == null) continue;
                Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
                List<String> names = methods.isEmpty() ? List.of("GET", "POST", "PUT", "DELETE") : methods.stream().map(Enum::name).toList();
                for (String address : info.getPatternValues()) for (String n : names) out.add(new Endpoint(n, address));
            }
        }
        return out;
    }

    /** Permission code to "administrators only", from the migration that creates them. */
    static Map<String, Boolean> permissions() throws IOException {
        Map<String, Boolean> out = new HashMap<>();
        Matcher m = Pattern.compile("\\('(\\w+)',\\s*'[^']*',\\s*(TRUE|FALSE),\\s*\\d+,\\s*'([a-z,]+)'\\)").matcher(Files.readString(V82));
        while (m.find()) for (String f : m.group(3).split(",")) out.put(m.group(1) + "." + f, m.group(2).equals("TRUE"));
        // Later migrations add theirs one by one: ('code.function', 'module', 'label', 'function', admin_only, order)
        Pattern one = Pattern.compile("\\('(\\w+\\.\\w+)',\\s*'\\w+',\\s*'[^']*',\\s*'\\w+',\\s*(TRUE|FALSE),\\s*\\d+\\)");
        try (var files = Files.list(V82.getParent())) {
            for (Path f : files.filter(x -> x.getFileName().toString().matches("V(8[3-9]|9\\d|[1-9]\\d\\d)__.*")).toList()) {
                Matcher n = one.matcher(Files.readString(f));
                while (n.find()) out.put(n.group(1), n.group(2).equals("TRUE"));
            }
        }
        return out;
    }

    @Test
    void everyAddressHasARule() throws Exception {
        EndpointRules rules = new EndpointRules();
        List<Endpoint> all = endpoints();
        assertTrue(all.size() > 450, "found only " + all.size());
        List<String> missing = all.stream().filter(e -> rules.find(e.method, e.address).isEmpty()).map(Object::toString).sorted().toList();
        assertEquals(List.of(), missing, "add these to " + EndpointRules.FILE);
    }

    @Test
    void everyRuleIsUsed() throws Exception {
        EndpointRules rules = new EndpointRules();
        Set<EndpointRules.Rule> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Endpoint e : endpoints()) rules.find(e.method, e.address).ifPresent(used::add);
        assertEquals(List.of(), rules.all().stream().filter(r -> !used.contains(r)).map(r -> r.method() + " " + r.pattern()).toList());
    }

    @Test
    void rulesNameRealPermissionsAndWideOnesStayWithAdministrators() throws Exception {
        Map<String, Boolean> known = permissions();
        assertTrue(known.size() > 50, "found only " + known.size());
        for (var r : new EndpointRules().all()) {
            for (String code : r.needs().stream().flatMap(List::stream).toList()) {
                assertTrue(known.containsKey(code), r + " names an unknown permission");
                if (r.wide()) assertTrue(known.get(code), r + " would open new addresses to everyone with " + code);
            }
            if (r.wide()) assertFalse(r.needs().isEmpty(), r.toString());
        }
    }

    @Test
    void theRolePreviewUsesTheSameExpressionAsTheMigration() throws Exception {
        Pattern p = Pattern.compile("CASE regexp_replace.*?\\n\\s*END", Pattern.DOTALL);
        String[] both = new String[2];
        int i = 0;
        for (Path f : new Path[]{V82, Path.of("../PREVIEW-ROLES.sh")}) {
            Matcher m = p.matcher(Files.readString(f).replace("\r", ""));
            assertTrue(m.find(), f.toString());
            both[i++] = m.group();
        }
        assertEquals(both[0], both[1]);
    }
}
