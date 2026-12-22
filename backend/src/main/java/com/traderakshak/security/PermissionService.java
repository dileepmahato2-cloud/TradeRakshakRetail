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
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * What each login may do: the role's permissions, then the login's own overrides, then the rules
 * nobody can tick away - a super admin always has everything, and changing permissions
 * ({@code permissions.edit}) stays with the Super Admin and Admins.
 *
 * <p>Since 2026-12-16 any other function, administrator-only ones included, can be given to any role
 * or login: the Super Admin gives anything; an Admin with {@code permissions.edit} gives what they
 * hold, but cannot change the Super Admin or Admin roles or logins. Whose data a screen shows is still
 * decided by the screen (own rows for users, all rows for staff), and institute logins still reach
 * only the addresses in access/institute-data.txt, on delayed data.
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
                         Map<Long, Map<String, Boolean>> users, boolean enforcing, Map<Long, Set<String>> ceilings) {}

    /** Roles an institute ceiling applies to (design v5, section 3). */
    public static final Set<String> INSTITUTE_ROLES = Set.of("INSTITUTE", FACILITATOR, "STUDENT");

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
        Map<Long, Set<String>> ceilings = new HashMap<>();
        try {
            jdbc.query("SELECT institution_id,permission_code FROM acl_institute_permissions", r -> {
                ceilings.computeIfAbsent(r.getLong(1), k -> new HashSet<>()).add(r.getString(2));
            });
        } catch (Exception e) { /* table not there yet (before V92) */ }
        return new State(System.currentTimeMillis(), permissions, roles, users, !watching, ceilings);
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
    public Set<String> of(User u) { return effective(state(), roleOf(u), u.getId(), u.getInstitutionId()); }

    private Set<String> effective(State s, String role, Long userId) { return effective(s, role, userId, null); }

    /**
     * An institute login holds what its role and own overrides give, never more than its institute holds once a
     * ceiling is set (no ceiling rows = no ceiling). Removing a permission from the institute removes it from all
     * its users at once, because it is applied here rather than copied.
     */
    private Set<String> effective(State s, String role, Long userId, Long institutionId) {
        Set<String> base = effectiveNoCeiling(s, role, userId);
        Set<String> ceiling = institutionId == null || !INSTITUTE_ROLES.contains(role) ? null : s.ceilings.get(institutionId);
        if (ceiling == null) return base;
        base.retainAll(ceiling);
        return base;
    }

    private Set<String> effectiveNoCeiling(State s, String role, Long userId) {
        if (SUPER.equals(role)) return new LinkedHashSet<>(s.permissions.keySet());
        Set<String> fromRole = s.roles.getOrDefault(role, Set.of());
        Map<String, Boolean> own = userId == null ? Map.of() : s.users.getOrDefault(userId, Map.of());
        return s.permissions.values().stream()
            .filter(p -> mayHold(role, p))
            .map(Permission::code)
            .filter(c -> own.getOrDefault(c, fromRole.contains(c)))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Real money stays with company logins (2026-12-18): real orders, broker connections and Auto Buy &
     * Sell are held only by the Super Admin, Admins and Employees (STAFF). Retail, Training Institute,
     * Facilitator, Student and Distributor logins paper trade only, whatever a role, login or template
     * grant says; such a grant is refused when saved and has no effect if it is already stored.
     */
    public static final Set<String> REAL_TRADING_MODULES = Set.of("real_trading", "broker", "auto_trade");
    public static final Set<String> COMPANY_ROLES = Set.of(SUPER, ADMIN, "STAFF");

    public static boolean realTradingRole(String role) { return COMPANY_ROLES.contains(role); }

    /** Changing permissions stays with the Super Admin and Admins; real trading with company logins; every other function may go to any role. */
    private static boolean mayHold(String role, Permission p) {
        if (p.code.equals(EDIT)) return administrator(role);
        if (REAL_TRADING_MODULES.contains(p.module)) return realTradingRole(role);
        return true;
    }

    private static final String EDIT = "permissions.edit";

    /** Who may change role and login permissions: the Super Admin, and an Admin holding permissions.edit. */
    public boolean mayGrant(User actor) {
        return actor != null && (actor.isSuperAdmin() || (ADMIN.equals(roleOf(actor)) && can(actor, EDIT)));
    }

    private void requireGrant(User actor) { if (!mayGrant(actor)) throw AccessGuard.denied(); }

    /** An Admin never changes the Super Admin or Admin roles or logins; only the Super Admin does. */
    private static void requireReach(User actor, String role) {
        if (!actor.isSuperAdmin() && administrator(role))
            throw new TradeRakshakException("ACL-001", "Only the Super Admin can change the Super Admin and Admin permissions.");
    }

    /** What this login may tick on for others: everything for the Super Admin; what they hold, without permissions.edit, for an Admin. */
    private Set<String> grantable(State s, User actor) {
        if (actor.isSuperAdmin()) return s.permissions.keySet();
        Set<String> mine = effective(s, roleOf(actor), actor.getId(), actor.getInstitutionId());
        mine.remove(EDIT);
        mine.removeAll(SUPER_ADMIN_GRANTS);
        return mine;
    }

    /**
     * Permissions only the Super Admin may give or take away (Prompt 4): Stock Picks and the sector action
     * labels. An Admin, institute or template holding one still cannot pass it on.
     */
    public static final Set<String> SUPER_ADMIN_GRANTS = Set.of("stock_picks.view", "sector_labels.view");

    private static void requireSuperFor(User actor, String code) {
        if (SUPER_ADMIN_GRANTS.contains(code) && !actor.isSuperAdmin())
            throw new TradeRakshakException("ACL-006", "Only the Super Admin can give or remove this permission: " + code);
    }

    /** True when this login holds at least one administrator function, given to them on the Permissions screen. */
    public boolean holdsAdminFunction(User u) {
        if (u == null) return false;
        State s = state();
        return of(u).stream().map(s.permissions::get).anyMatch(p -> p != null && p.adminOnly);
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
                // Everyone lands on Home when they hold it (revamp, UI prototype); otherwise on their first page.
                if (home == null || route.equals("/home")) home = route;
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
        boolean canEdit = mayGrant(actor);
        out.put("canEdit", canEdit);
        out.put("isSuper", actor.isSuperAdmin());
        out.put("grantable", canEdit ? new TreeSet<>(grantable(s, actor)) : Set.of());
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
        requireGrant(actor);
        List<Boolean> locked = jdbc.queryForList("SELECT locked FROM acl_roles WHERE code=?", Boolean.class, role);
        if (locked.isEmpty()) throw new TradeRakshakException("ACL-404", "Unknown role: " + role);
        if (locked.get(0)) throw new TradeRakshakException("ACL-001", "This role's permissions cannot be changed.");
        requireReach(actor, role);
        State s = load();
        Set<String> before = effective(s, role, null), after = new TreeSet<>(), allowed = grantable(s, actor);
        // What the actor cannot give they cannot take away either: those stay as they were.
        for (String c : before) if (!allowed.contains(c)) after.add(c);
        for (String c : wanted) {
            Permission p = givable(s, role, c);
            if (!allowed.contains(c)) {
                if (!before.contains(c)) throw new TradeRakshakException("ACL-004", "You do not hold " + p.label + " (" + c + "), so you cannot give it.");
                continue;
            }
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
        if (!mayHold(role, p))
            throw new TradeRakshakException("ACL-002", REAL_TRADING_MODULES.contains(p.module)
                ? p.label + " is for company logins only (Super Admin, Admin, Employee). Other logins use paper trading."
                : p.label + " is for administrators only.");
        return p;
    }

    /** @param overrides permission to TRUE (allow) or FALSE (deny); anything left out follows the role. */
    @Transactional
    public void saveUser(User actor, User target, Map<String, Boolean> overrides) {
        requireGrant(actor);
        String role = roleOf(target);
        if (SUPER.equals(role))
            throw new TradeRakshakException("ACL-001", "This login's permissions cannot be changed.");
        requireReach(actor, role);
        if (actor.getId().equals(target.getId()))
            throw new TradeRakshakException("ACL-005", "You cannot change your own access.");
        State s = load();
        Set<String> allowed = grantable(s, actor);
        Map<String, Boolean> before = s.users.getOrDefault(target.getId(), Map.of());
        overrides.forEach((c, allow) -> {
            Permission p = Boolean.TRUE.equals(allow) ? givable(s, role, c) : known(s, c);
            // An Admin may not hand out, nor clear, an override for something they do not hold.
            if (!allowed.contains(c) && !Objects.equals(allow, before.get(c)))
                throw new TradeRakshakException("ACL-004", "You do not hold " + p.label + " (" + c + "), so you cannot change it.");
        });
        for (Map.Entry<String, Boolean> e : before.entrySet())
            if (!allowed.contains(e.getKey()) && !overrides.containsKey(e.getKey()))
                throw new TradeRakshakException("ACL-004", "You do not hold " + e.getKey() + ", so you cannot change it.");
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

    // ── Institute ceiling ────────────────────────────────────────────────────

    /**
     * The permissions an institute may hold: every function but changing permissions. Institute logins still
     * reach only the addresses in access/institute-data.txt, on delayed data, whatever is ticked here.
     */
    public Map<String, Object> ceiling(Long institutionId) {
        State s = load();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("institution_id", institutionId);
        out.put("set", institutionId != null && s.ceilings.containsKey(institutionId));
        out.put("allowed", new TreeSet<>(institutionId == null ? Set.of() : s.ceilings.getOrDefault(institutionId, Set.of())));
        out.put("permissions", s.permissions.values().stream().filter(p -> !p.code.equals(EDIT)).map(p -> Map.of(
            "code", p.code, "module", p.module, "label", p.label, "function", p.function)).toList());
        out.put("institutes", jdbc.queryForList("SELECT id, name, COALESCE(status,'active') AS status FROM institutions WHERE id <> ? ORDER BY name", 1L));
        return out;
    }

    /** Sets the ceiling; {@code clear} removes it (the institute's users then follow their roles again). */
    @Transactional
    public void saveCeiling(User actor, Long institutionId, Collection<String> allowed, boolean clear) {
        if (institutionId == null || institutionId == 1L) throw new TradeRakshakException("ACL-003", "Pick an institute.");
        State s = load();
        Set<String> before = new TreeSet<>(s.ceilings.getOrDefault(institutionId, Set.of())), after = new TreeSet<>();
        Set<String> mine = grantable(s, actor);
        // Clearing lets the institute's users follow their roles again, which only the Super Admin may decide.
        if (clear && !actor.isSuperAdmin()) throw new TradeRakshakException("ACL-001", "Only the Super Admin can remove an institute's limit.");
        if (!clear) for (String c : before) if (!mine.contains(c)) after.add(c);   // not theirs to take away
        if (!clear) for (String c : allowed) {
            Permission p = known(s, c);
            if (c.equals(EDIT)) throw new TradeRakshakException("ACL-002", "Changing permissions cannot be given to an institute.");
            if (!mine.contains(c)) {
                if (!before.contains(c)) throw new TradeRakshakException("ACL-004", "You do not hold " + p.label + " (" + c + "), so you cannot give it.");
                continue;
            }
            String view = p.module + ".view";
            if (allowed.contains(view) || !s.permissions.containsKey(view)) after.add(c);
        }
        jdbc.update("DELETE FROM acl_institute_permissions WHERE institution_id=?", institutionId);
        for (String c : after)
            jdbc.update("INSERT INTO acl_institute_permissions(institution_id,permission_code,updated_by) VALUES (?,?,?)", institutionId, c, actor.getId());
        audit.record(actor, clear ? "INSTITUTE_CEILING_CLEARED" : "INSTITUTE_CEILING", "INSTITUTE", institutionId, null, institutionId,
            Map.of("added", minus(after, before), "removed", minus(before, after)));
        changed();
    }

    /**
     * An Institute Admin passes permissions to a facilitator or student of the same institute: never beyond the
     * institute ceiling, and never what the admin does not hold. TRUE allows, FALSE blocks, absent follows the role.
     */
    @Transactional
    public void saveUserWithinInstitute(User actor, User target, Map<String, Boolean> overrides) {
        if (!"INSTITUTE".equals(roleOf(actor)) || target.getInstitutionId() == null
                || !target.getInstitutionId().equals(actor.getInstitutionId()))
            throw AccessGuard.denied();
        String role = roleOf(target);
        if (!FACILITATOR.equals(role) && !"STUDENT".equals(role))
            throw new TradeRakshakException("ACL-001", "Only facilitators and students of your institute can be changed here.");
        State s = load();
        Set<String> mine = effective(s, roleOf(actor), actor.getId(), actor.getInstitutionId());
        Set<String> ceiling = s.ceilings.get(actor.getInstitutionId());
        overrides.forEach((c, allow) -> {
            Permission p = Boolean.TRUE.equals(allow) ? givable(s, role, c) : known(s, c);
            requireSuperFor(actor, c);
            if (Boolean.TRUE.equals(allow) && (!mine.contains(c) || (ceiling != null && !ceiling.contains(c))))
                throw new TradeRakshakException("ACL-004", p.label + " is not held by your institute, so it cannot be passed on.");
        });
        Map<String, Boolean> before = s.users.getOrDefault(target.getId(), Map.of());
        jdbc.update("DELETE FROM acl_user_permissions WHERE user_id=?", target.getId());
        overrides.forEach((c, allow) -> {
            if (allow != null) jdbc.update("INSERT INTO acl_user_permissions(user_id,permission_code,allowed,updated_by) VALUES (?,?,?,?)",
                target.getId(), c, allow, actor.getId());
        });
        audit.user(actor, "INSTITUTE_USER_PERMISSIONS", target, Map.of("before", before, "after", overrides));
        changed();
    }

    // ── Employee templates ───────────────────────────────────────────────────

    public Map<String, Object> templates() {
        State s = load();
        Map<String, Set<String>> perms = new HashMap<>();
        jdbc.query("SELECT template_code, permission_code FROM acl_template_permissions", r -> {
            perms.computeIfAbsent(r.getString(1), k -> new TreeSet<>()).add(r.getString(2));
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templates", jdbc.queryForList("SELECT code, label, description FROM acl_role_templates ORDER BY sort_order").stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>(t);
            m.put("permissions", perms.getOrDefault((String) t.get("code"), Set.of()));
            return m;
        }).toList());
        out.put("catalogue", s.permissions.values().stream().filter(p -> !p.code.equals("permissions.edit")).map(p -> Map.of(
            "code", p.code, "module", p.module, "label", p.label, "function", p.function)).toList());
        out.put("employees", jdbc.queryForList("SELECT u.id, u.name, u.email, u.status, t.template_code, t.applied_at FROM users u "
            + "LEFT JOIN acl_user_templates t ON t.user_id = u.id WHERE u.role_code = ? ORDER BY u.name", "STAFF"));
        return out;
    }

    @Transactional
    public void saveTemplate(User actor, String code, Collection<String> wanted) {
        State s = load();
        if (jdbc.queryForList("SELECT 1 FROM acl_role_templates WHERE code=?", code).isEmpty())
            throw new TradeRakshakException("ACL-404", "Unknown template: " + code);
        Set<String> mine = of(actor);
        for (String c : wanted) {
            known(s, c);
            if (c.equals("permissions.edit")) throw new TradeRakshakException("ACL-002", "Changing permissions stays with the Super Admin.");
            requireSuperFor(actor, c);
            if (!mine.contains(c)) throw new TradeRakshakException("ACL-004", "You cannot put a permission you do not hold into a template: " + c);
        }
        jdbc.update("DELETE FROM acl_template_permissions WHERE template_code=?", code);
        for (String c : new TreeSet<>(wanted))
            jdbc.update("INSERT INTO acl_template_permissions(template_code,permission_code) VALUES (?,?)", code, c);
        jdbc.update("UPDATE acl_role_templates SET updated_by=?, updated_at=now() WHERE code=?", actor.getId(), code);
        audit.record(actor, "TEMPLATE_PERMISSIONS", "TEMPLATE", null, code, null, Map.of("permissions", new TreeSet<>(wanted)));
    }

    /**
     * Gives an employee (STAFF login) exactly the permissions of a template, as their own overrides.
     * Nobody grants what they do not hold, and nobody changes their own access.
     */
    @Transactional
    public void applyTemplate(User actor, User target, String code) {
        if (!"STAFF".equals(roleOf(target))) throw new TradeRakshakException("ACL-001", "Templates are for employee (Staff) logins.");
        if (actor.getId().equals(target.getId())) throw new TradeRakshakException("ACL-005", "You cannot change your own access.");
        if (jdbc.queryForList("SELECT 1 FROM acl_role_templates WHERE code=?", code).isEmpty())
            throw new TradeRakshakException("ACL-404", "Unknown template: " + code);
        State s = load();
        Set<String> wanted = new TreeSet<>(jdbc.queryForList("SELECT permission_code FROM acl_template_permissions WHERE template_code=?", String.class, code));
        Set<String> mine = of(actor);
        for (String c : wanted) {
            Permission p = givable(s, "STAFF", c);
            requireSuperFor(actor, c);
            if (!mine.contains(c)) throw new TradeRakshakException("ACL-004", "You do not hold " + p.label + " (" + c + "), so you cannot give it.");
        }
        Set<String> fromRole = s.roles.getOrDefault("STAFF", Set.of());
        Map<String, Boolean> before = s.users.getOrDefault(target.getId(), Map.of());
        jdbc.update("DELETE FROM acl_user_permissions WHERE user_id=?", target.getId());
        for (Permission p : s.permissions.values()) {
            if (!mayHold("STAFF", p)) continue;
            boolean want = wanted.contains(p.code), role = fromRole.contains(p.code);
            if (want != role) jdbc.update("INSERT INTO acl_user_permissions(user_id,permission_code,allowed,updated_by) VALUES (?,?,?,?)",
                target.getId(), p.code, want, actor.getId());
        }
        jdbc.update("INSERT INTO acl_user_templates(user_id,template_code,applied_by,applied_at) VALUES (?,?,?,now()) "
            + "ON CONFLICT (user_id) DO UPDATE SET template_code=EXCLUDED.template_code, applied_by=EXCLUDED.applied_by, applied_at=now()",
            target.getId(), code, actor.getId());
        audit.user(actor, "TEMPLATE_APPLIED", target, Map.of("template", code, "before", before, "permissions", wanted));
        changed();
    }


    private static void requireSuper(User actor) { if (!actor.isSuperAdmin()) throw AccessGuard.denied(); }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        return out;
    }

}
