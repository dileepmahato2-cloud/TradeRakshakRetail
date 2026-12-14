package com.traderakshak.security;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.service.AuditLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * What each login may do: the role's permissions, then the login's own overrides, then the two
 * rules nobody can tick away - a super admin always has everything, and an administrator-only
 * permission never reaches another role.
 */
@Service @RequiredArgsConstructor @Slf4j
public class PermissionService {

    public static final String SUPER = "SUPER_ADMIN", ADMIN = "ADMIN", DISTRIBUTOR = "DISTRIBUTOR", FACILITATOR = "FACILITATOR";
    /** With no role on the account (a row saved outside the application), the one that can do least. */
    private static final String LEAST = "STAFF";
    private static final long MAX_AGE_MS = 60_000;

    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    public record Permission(String code, String module, String label, String function, boolean adminOnly) {}

    private record State(long loadedAt, Map<String, Permission> permissions, Map<String, Set<String>> roles,
                         Map<Long, Map<String, Boolean>> users, boolean enforcing) {}

    private volatile State state;

    private State state() {
        State s = state;
        if (s == null || System.currentTimeMillis() - s.loadedAt > MAX_AGE_MS) state = s = load();
        return s;
    }

    private State load() {
        Map<String, Permission> permissions = new LinkedHashMap<>();
        jdbc.query("SELECT code,module,module_label,function,admin_only FROM acl_permissions ORDER BY sort_order", r -> {
            permissions.put(r.getString(1), new Permission(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getBoolean(5)));
        });
        Map<String, Set<String>> roles = new HashMap<>();
        jdbc.query("SELECT role_code,permission_code FROM acl_role_permissions", r -> {
            roles.computeIfAbsent(r.getString(1), k -> new HashSet<>()).add(r.getString(2));
        });
        Map<Long, Map<String, Boolean>> users = new HashMap<>();
        jdbc.query("SELECT user_id,permission_code,allowed FROM acl_user_permissions", r -> {
            users.computeIfAbsent(r.getLong(1), k -> new HashMap<>()).put(r.getString(2), r.getBoolean(3));
        });
        // Only the word LOG switches refusing off; a missing row does not.
        boolean watching = !jdbc.queryForList("SELECT 1 FROM acl_mode WHERE mode='LOG'").isEmpty();
        return new State(System.currentTimeMillis(), permissions, roles, users, !watching);
    }

    /** Read again once the change is committed; before that another request would keep the old rows. */
    private void changed() {
        state = null;
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { state = null; }
            });
    }

    // ── Questions ────────────────────────────────────────────────────────────

    public static String roleOf(User u) { return u.getRoleCode() == null ? LEAST : u.getRoleCode(); }

    private static boolean administrator(String role) { return SUPER.equals(role) || ADMIN.equals(role); }

    /** Everything this login may do, in the order of the Permissions screen. */
    public Set<String> of(User u) { return effective(state(), roleOf(u), u.getId()); }

    private Set<String> effective(State s, String role, Long userId) {
        if (SUPER.equals(role)) return s.permissions.keySet();
        if (DISTRIBUTOR.equals(role)) return Set.of();
        Set<String> fromRole = s.roles.getOrDefault(role, Set.of());
        Map<String, Boolean> own = userId == null ? Map.of() : s.users.getOrDefault(userId, Map.of());
        return s.permissions.values().stream()
            .filter(p -> mayHold(role, p))
            .map(Permission::code)
            .filter(c -> own.getOrDefault(c, fromRole.contains(c)))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Changing permissions is the super admin's alone; administrator permissions stay with administrators. */
    private static boolean mayHold(String role, Permission p) {
        return SUPER.equals(role) || (!p.code.equals("permissions.edit") && (administrator(role) || !p.adminOnly));
    }

    public boolean can(User u, String permission) { return u != null && of(u).contains(permission); }

    /** A check inside a controller, where the address alone does not say what is being asked for. */
    public void require(User u, String permission, String method, String address) {
        if (!can(u, permission)) refuse(u, method, address, permission, false);
    }

    boolean allows(User u, EndpointRules.Rule rule) {
        if (rule.needs().isEmpty()) return true;
        Set<String> mine = of(u);
        return rule.needs().stream().allMatch(any -> any.stream().anyMatch(mine::contains));
    }

    // ── Refusals ─────────────────────────────────────────────────────────────

    private record Seen(String role, String method, String endpoint, boolean blocked) {}
    private record Hits(long n, Long user, String needed) {}
    private final Map<Seen, Hits> seen = new ConcurrentHashMap<>();

    /** Written down either way; refused once the owner has switched from watching to enforcing, or {@code always}. */
    void refuse(User u, String method, String address, String needed, boolean always) {
        boolean block = always || state().enforcing;
        seen.merge(new Seen(roleOf(u), method, address, block), new Hits(1, u.getId(), needed),
            (a, b) -> new Hits(a.n + b.n, b.user, b.needed));
        if (block) throw AccessGuard.denied();
    }

    /** In batches: a refused screen that polls must not turn into a database write per poll. */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void saveRefusals() {
        for (Seen k : List.copyOf(seen.keySet())) {
            Hits h = seen.remove(k);
            if (h == null) continue;
            try {
                jdbc.update("INSERT INTO acl_refusals(role_code,method,endpoint,blocked,needed,hits,last_user_id) VALUES (?,?,?,?,?,?,?) "
                    + "ON CONFLICT (role_code,method,endpoint,blocked) DO UPDATE SET hits=acl_refusals.hits+EXCLUDED.hits,"
                    + "needed=EXCLUDED.needed,last_user_id=EXCLUDED.last_user_id,last_at=now()",
                    k.role, k.method, k.endpoint, k.blocked, h.needed, h.n, h.user);
            } catch (Exception e) {
                log.warn("[Access] Could not save refusals for {} {}: {}", k.method, k.endpoint, e.getMessage());
            }
        }
    }

    // ── What the browser gets ────────────────────────────────────────────────

    /** The role, the permissions, and the sidebar built from them. */
    public Map<String, Object> me(User u) {
        String role = roleOf(u);
        Set<String> mine = of(u);
        Map<String, Map<String, Object>> sections = new LinkedHashMap<>(), parents = new HashMap<>();
        String home = null;
        for (Map<String, Object> r : jdbc.queryForList("SELECT menu_key,parent_key,section,label,route,icon,permission_code,for_admin "
                + "FROM acl_menu_items ORDER BY sort_order")) {
            if (!mine.contains(r.get("permission_code"))
                || (administrator(role) && !Boolean.TRUE.equals(r.get("for_admin")))) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            for (String k : new String[]{"label", "route", "icon"}) item.put(k, r.get(k));
            String parent = (String) r.get("parent_key"), route = (String) r.get("route");
            if (parent == null) {
                list(sections.computeIfAbsent((String) r.get("section"), s -> new LinkedHashMap<>(Map.of("label", s))), "items").add(item);
                parents.put((String) r.get("menu_key"), item);
                // Administrators land on Stock Upload as they always have; others on their first page.
                if (home == null || route.equals("/stock-tracker")) home = route;
            } else if (parents.containsKey(parent)) {
                list(parents.get(parent), "children").add(item);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", role);
        out.put("roleLabel", jdbc.queryForList("SELECT label FROM acl_roles WHERE code=?", String.class, role).stream().findFirst().orElse(role));
        out.put("permissions", mine);
        out.put("menu", sections.values());
        out.put("home", home);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> owner, String key) {
        return (List<Map<String, Object>>) owner.computeIfAbsent(key, k -> new ArrayList<Map<String, Object>>());
    }

    // ── The Permissions screen ───────────────────────────────────────────────

    public Map<String, Object> catalogue(User actor) {
        State s = load();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("canEdit", actor.isSuperAdmin());
        out.put("mode", s.enforcing ? "ENFORCE" : "LOG");
        out.put("permissions", s.permissions.values());
        out.put("roles", jdbc.queryForList("SELECT r.code,r.label,r.note,r.locked,(SELECT COUNT(*) FROM users u WHERE u.role_code=r.code) AS users "
            + "FROM acl_roles r ORDER BY r.sort_order").stream().map(r -> {
                Map<String, Object> m = new LinkedHashMap<>(r);
                m.put("allowed", effective(s, (String) r.get("code"), null));
                return m;
            }).toList());
        return out;
    }

    @Transactional
    public void saveRole(User actor, String role, Collection<String> wanted) {
        requireSuper(actor);
        List<Boolean> locked = jdbc.queryForList("SELECT locked FROM acl_roles WHERE code=?", Boolean.class, role);
        if (locked.isEmpty()) throw new TradeRakshakException("ACL-404", "Unknown role: " + role);
        if (locked.get(0)) throw new TradeRakshakException("ACL-001", "This role's permissions cannot be changed.");
        State s = load();
        Set<String> before = effective(s, role, null), after = new TreeSet<>();
        for (String c : wanted) {
            Permission p = givable(s, role, c);
            // Without View the rest of a module means nothing, so it goes too.
            String view = p.module + ".view";
            if (wanted.contains(view) || !s.permissions.containsKey(view)) after.add(c);
        }
        jdbc.update("DELETE FROM acl_role_permissions WHERE role_code=?", role);
        for (String c : after)
            jdbc.update("INSERT INTO acl_role_permissions(role_code,permission_code,updated_by) VALUES (?,?,?)", role, c, actor.getId());
        audit.record(actor, "ROLE_PERMISSIONS", "ROLE", null, role, null, Map.of("added", minus(after, before), "removed", minus(before, after)));
        changed();
    }

    private static Permission known(State s, String code) {
        Permission p = s.permissions.get(code);
        if (p == null) throw new TradeRakshakException("ACL-404", "Unknown permission: " + code);
        return p;
    }

    private static Permission givable(State s, String role, String code) {
        Permission p = known(s, code);
        if (!mayHold(role, p)) throw new TradeRakshakException("ACL-002", p.label + " is for administrators only.");
        return p;
    }

    /** @param overrides permission to TRUE (allow) or FALSE (deny); anything left out follows the role. */
    @Transactional
    public void saveUser(User actor, User target, Map<String, Boolean> overrides) {
        requireSuper(actor);
        String role = roleOf(target);
        if (SUPER.equals(role) || DISTRIBUTOR.equals(role))
            throw new TradeRakshakException("ACL-001", "This login's permissions cannot be changed.");
        State s = load();
        overrides.forEach((c, allow) -> {
            if (Boolean.TRUE.equals(allow)) givable(s, role, c); else known(s, c);
        });
        Map<String, Boolean> before = s.users.getOrDefault(target.getId(), Map.of());
        jdbc.update("DELETE FROM acl_user_permissions WHERE user_id=?", target.getId());
        overrides.forEach((c, allow) -> {
            if (allow != null) jdbc.update("INSERT INTO acl_user_permissions(user_id,permission_code,allowed,updated_by) VALUES (?,?,?,?)",
                target.getId(), c, allow, actor.getId());
        });
        audit.user(actor, "USER_PERMISSIONS", target, Map.of("before", before, "after", overrides));
        changed();
    }

    public Map<String, Object> user(User target) {
        State s = load();
        String role = roleOf(target);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", target.getId());
        out.put("role", role);
        out.put("fromRole", effective(s, role, null));
        out.put("overrides", s.users.getOrDefault(target.getId(), Map.of()));
        return out;
    }

    public List<Map<String, Object>> users() {
        return jdbc.queryForList("SELECT u.id,u.name,u.email,u.status,u.role_code AS role,COALESCE(i.name,'') AS institute,"
            + "(SELECT COUNT(*) FROM acl_user_permissions p WHERE p.user_id=u.id) AS overrides "
            + "FROM users u LEFT JOIN institutions i ON i.id=u.institution_id ORDER BY u.name,u.id");
    }

    public List<Map<String, Object>> refusals() {
        saveRefusals();
        return jdbc.queryForList("SELECT COALESCE(r.label,x.role_code) AS role,x.method,x.endpoint,x.needed,x.blocked,x.hits,"
            + "to_char(x.last_at AT TIME ZONE 'Asia/Kolkata','DD Mon YYYY HH24:MI') AS last_at,COALESCE(u.email,'') AS last_user "
            + "FROM acl_refusals x LEFT JOIN acl_roles r ON r.code=x.role_code LEFT JOIN users u ON u.id=x.last_user_id "
            + "ORDER BY x.last_at DESC LIMIT 500");
    }

    @Transactional
    public void clearRefusals(User actor) {
        requireSuper(actor);
        seen.clear();
        jdbc.update("DELETE FROM acl_refusals");
    }

    @Transactional
    public void setMode(User actor, String mode) {
        requireSuper(actor);
        if (!"LOG".equals(mode) && !"ENFORCE".equals(mode)) throw new TradeRakshakException("ACL-003", "Unknown mode: " + mode);
        jdbc.update("INSERT INTO acl_mode(id,mode,changed_by) VALUES (1,?,?) ON CONFLICT (id) DO UPDATE SET "
            + "mode=EXCLUDED.mode,changed_by=EXCLUDED.changed_by,changed_at=now()", mode, actor.getId());
        audit.record(actor, "PERMISSION_MODE", null, null, null, null, Map.of("mode", mode));
        changed();
    }

    private static void requireSuper(User actor) { if (!actor.isSuperAdmin()) throw AccessGuard.denied(); }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        return out;
    }

}
