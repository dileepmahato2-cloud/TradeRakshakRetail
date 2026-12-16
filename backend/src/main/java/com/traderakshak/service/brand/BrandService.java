package com.traderakshak.service.brand;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AppConfigService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.support.SupportException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Phase 7 white label (design v5 section 11). No code, no CSS, no scripts: a brand is a small set of checked values.
 * Draft → checks → publish as a numbered version → rollback re-publishes an earlier one. Institution 1 is the
 * platform itself, so its brand is the platform default. A brand only changes looks; it never grants access.
 * Market colours (up, down, warning), the data chip and the risk wording are not part of a brand at all.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BrandService {

    public static final long PLATFORM = 1L;
    public static final String ADMIN_PERM = "white_label.edit", INSTITUTE_PERM = "brand.edit";
    static final ObjectMapper JSON = new ObjectMapper();
    static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");
    static final Pattern EMAIL = Pattern.compile("^[^@\\s<>]{1,64}@[A-Za-z0-9.-]{1,190}\\.[A-Za-z]{2,}$");
    static final Pattern PHONE = Pattern.compile("^[+0-9 ()-]{6,20}$");
    static final Pattern URL = Pattern.compile("^https://[A-Za-z0-9.-]+(/[^\\s<>\"']*)?$");
    static final Pattern SUB = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{1,28}[a-z0-9])$");
    /** Names that imitate this platform, a broker, an exchange, a depository or a regulator. */
    static final List<String> RESERVED_LONG = List.of("traderakshak", "rakshak", "zerodha", "upstox", "angelone", "angelbroking", "groww",
        "fyers", "dhan", "icicidirect", "hdfcsec", "kotaksecurities", "sharekhan", "motilaloswal", "5paisa", "paytmmoney", "nseindia",
        "bseindia", "ncdex", "nsdl", "cdsl", "amfi", "irdai", "sebi", "nationalstockexchange", "bombaystockexchange", "reservebank");
    static final Set<String> RESERVED_WORDS = Set.of("nse", "bse", "mcx", "rbi", "kite", "angel", "admin", "support", "official", "www", "api", "mail");
    /** Menu routes an institute may never hide: support, notifications and profile keep users safe. */
    static final Set<String> ALWAYS_SHOWN = Set.of("/support/requests", "/notification-center", "/profile", "/feedback", "/issues");

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final AppConfigService settings;
    private final AuditLog audit;

    // ── Who may edit which brand ────────────────────────────────────────────

    boolean superAdmin(User u) { return "SUPER_ADMIN".equals(PermissionService.roleOf(u)); }

    /**
     * Super Admin: any brand. Platform brand staff (white_label.edit): their assigned institutes only; an Admin with no
     * assignment is not limited (design v5 11.1 and section 3). Institute Admin (brand.edit): their own institute, and
     * only when white label is included for it.
     */
    void requireEdit(User u, long inst) {
        if (superAdmin(u)) return;
        Set<String> p = permissions.of(u);
        if (p.contains(ADMIN_PERM)) {
            Set<Long> assigned = assigned(u.getId());
            if (unlimited(u, assigned)) return;
            if (inst != PLATFORM && assigned.contains(inst)) return;
            throw new SupportException(403, "BRAND-403", "This institute is not assigned to you. A Super Admin assigns institutes under Permissions.");
        }
        if (p.contains(INSTITUTE_PERM) && u.getInstitutionId() != null && u.getInstitutionId() == inst && inst != PLATFORM) {
            if (!allowed(inst)) throw new SupportException(403, "BRAND-402", "White label is not included for your institute. Ask TradeRakshak to switch it on.");
            return;
        }
        throw new SupportException(403, "BRAND-403", "This brand is not open to this login.");
    }

    /** An Admin with no assigned institute keeps every brand; anyone else holding white_label.edit is limited. */
    boolean unlimited(User u, Set<Long> assigned) { return "ADMIN".equals(PermissionService.roleOf(u)) && assigned.isEmpty(); }

    public Set<Long> assigned(long userId) {
        return new HashSet<>(jdbc.queryForList("SELECT institution_id FROM acl_user_institutes WHERE user_id = ?", Long.class, userId));
    }

    /** White label is included for this institute (the platform's own brand always is). */
    public boolean allowed(long inst) {
        if (inst == PLATFORM) return true;
        return jdbc.queryForList("SELECT white_label_allowed FROM institutions WHERE id = ?", Boolean.class, inst).stream().findFirst().orElse(false);
    }

    /** The institutes this login may open in the brand editor, with whether white label is included. */
    public List<Map<String, Object>> editable(User u) {
        String cols = "SELECT id, name, short_code, white_label_allowed FROM institutions";
        if (superAdmin(u)) return jdbc.queryForList(cols + " ORDER BY id");
        Set<String> p = permissions.of(u);
        if (p.contains(ADMIN_PERM)) {
            Set<Long> assigned = assigned(u.getId());
            if (unlimited(u, assigned)) return jdbc.queryForList(cols + " ORDER BY id");
            return jdbc.queryForList(cols + " WHERE id <> 1 AND id IN (SELECT institution_id FROM acl_user_institutes WHERE user_id = ?) ORDER BY id", u.getId());
        }
        if (p.contains(INSTITUTE_PERM) && u.getInstitutionId() != null)
            return jdbc.queryForList(cols + " WHERE id = ? AND id <> 1", u.getInstitutionId());
        return List.of();
    }

    /** Super Admin only: switches white label on or off for one institute. Its published brand stops showing when off. */
    public void setAllowed(User u, long inst, boolean allowed) {
        if (!superAdmin(u)) throw new SupportException(403, "BRAND-403", "Only a Super Admin decides which institutes have white label.");
        if (inst == PLATFORM) throw new SupportException(400, "BRAND-040", "The platform's own brand is always on.");
        if (jdbc.update("UPDATE institutions SET white_label_allowed = ? WHERE id = ?", allowed, inst) == 0)
            throw new SupportException(404, "BRAND-404", "No such institute.");
        audit.record(u, allowed ? "WHITE_LABEL_ON" : "WHITE_LABEL_OFF", "institution", inst, null, inst, Map.of());
    }

    // ── Defaults and reading ─────────────────────────────────────────────────

    Map<String, Object> defaults(long inst) {
        Map<String, Object> d = new LinkedHashMap<>();
        Map<String, Object> row = jdbc.queryForList("SELECT name, short_code, tagline, support_email, support_mobile FROM institutions WHERE id = ?", inst)
            .stream().findFirst().orElse(Map.of());
        d.put("displayName", str(row.get("name")).replace("™", "").isBlank() ? "TradeRakshak" : str(row.get("name")).replace("™", "").trim());
        d.put("shortName", str(row.get("short_code")));
        d.put("tagline", str(row.get("tagline")));
        d.put("primary", "#2563EB");
        d.put("accent", "#F0B429");
        d.put("theme", "light");
        d.put("loginHeading", "Welcome");
        d.put("loginText", "");
        d.put("supportEmail", str(row.get("support_email")));
        d.put("supportPhone", str(row.get("support_mobile")));
        d.put("termsUrl", "");
        d.put("privacyUrl", "");
        d.put("hiddenMenu", new ArrayList<String>());
        d.put("hidePoweredBy", false);
        d.put("logoLight", null);
        d.put("logoDark", null);
        d.put("favicon", null);
        return d;
    }

    private Map<String, Object> payload(long inst, String status) {
        return jdbc.queryForList("SELECT payload::text AS p FROM brand_version WHERE COALESCE(institution_id, 1) = ? AND status = ? ORDER BY version_no DESC LIMIT 1", inst, status)
            .stream().findFirst().map(r -> parse(str(r.get("p")))).orElse(null);
    }

    public Map<String, Object> live(long inst) { return payload(inst, "PUBLISHED"); }

    /** What the editor needs: draft (or the live brand, or defaults), live, versions, domains, checks. */
    public Map<String, Object> editor(User u, long inst) {
        requireEdit(u, inst);
        Map<String, Object> live = live(inst);
        Map<String, Object> draft = payload(inst, "DRAFT");
        if (draft == null) draft = live != null ? live : defaults(inst);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("institution", jdbc.queryForList("SELECT id, name, short_code FROM institutions WHERE id = ?", inst).stream().findFirst().orElse(Map.of("id", inst)));
        out.put("draft", draft);
        out.put("live", live);
        out.put("checks", checks(draft, inst));
        out.put("versions", jdbc.queryForList("SELECT v.version_no, v.status, v.note, v.published_at, pu.name AS published_by FROM brand_version v "
            + "LEFT JOIN users pu ON pu.id = v.published_by WHERE COALESCE(v.institution_id, 1) = ? AND v.version_no > 0 ORDER BY v.version_no DESC", inst));
        out.put("domains", jdbc.queryForList("SELECT id, host, kind, status, txt_token, cname_target, last_result, verified_at, last_checked_at FROM brand_domain "
            + "WHERE institution_id = ? AND status <> 'REMOVED' ORDER BY id", inst));
        out.put("menu", menuOptions());
        out.put("platform_domain", platformDomain());
        out.put("super_admin", superAdmin(u));
        out.put("can_hide_powered_by", superAdmin(u));
        return out;
    }

    /** Menu entries an institute's people could see, for the module switches. */
    List<Map<String, Object>> menuOptions() {
        return jdbc.queryForList("SELECT DISTINCT m.route, m.label, m.section, m.sort_order FROM acl_menu_items m JOIN acl_role_permissions rp ON rp.permission_code = m.permission_code "
            + "WHERE rp.role_code IN ('INSTITUTE', 'FACILITATOR', 'STUDENT') AND m.parent_key IS NULL ORDER BY m.sort_order").stream()
            .filter(r -> !ALWAYS_SHOWN.contains(str(r.get("route")))).toList();
    }

    String platformDomain() { return settings.getString("white_label.platform_domain", "").trim().toLowerCase(Locale.ROOT); }

    // ── Draft, checks, publish, rollback ────────────────────────────────────

    @Transactional
    public Map<String, Object> saveDraft(User u, long inst, Map<String, Object> in) {
        requireEdit(u, inst);
        Map<String, Object> clean = sanitize(in, inst, superAdmin(u), live(inst));
        upsertDraft(inst, clean, u.getId());
        return editor(u, inst);
    }

    void upsertDraft(long inst, Map<String, Object> clean, long by) {
        if (jdbc.update("UPDATE brand_version SET payload = CAST(? AS jsonb), created_by = ?, created_at = now() WHERE COALESCE(institution_id, 1) = ? AND status = 'DRAFT'",
                json(clean), by, inst) == 0)
            jdbc.update("INSERT INTO brand_version (institution_id, version_no, status, payload, created_by) VALUES (?, 0, 'DRAFT', CAST(? AS jsonb), ?)", inst, json(clean), by);
    }

    /** Plain text only, checked colours and links, known keys only. Whatever is not allowed is dropped or refused. */
    Map<String, Object> sanitize(Map<String, Object> in, long inst, boolean superAdmin, Map<String, Object> live) {
        Map<String, Object> d = defaults(inst), out = new LinkedHashMap<>();
        out.put("displayName", text(in.get("displayName"), 60, "Display name", true));
        out.put("shortName", text(in.get("shortName"), 16, "Short name", false));
        out.put("tagline", text(in.get("tagline"), 120, "Tagline", false));
        for (String k : List.of("primary", "accent")) {
            String c = str(in.get(k)).trim();
            if (!HEX.matcher(c).matches()) throw new SupportException(400, "BRAND-010", "Colours are written #RRGGBB.");
            out.put(k, c.toUpperCase(Locale.ROOT));
        }
        out.put("theme", "dark".equals(in.get("theme")) ? "dark" : "light");
        out.put("loginHeading", text(in.get("loginHeading"), 80, "Welcome heading", false));
        out.put("loginText", text(in.get("loginText"), 400, "Welcome text", false));
        String email = str(in.get("supportEmail")).trim();
        if (!email.isEmpty() && !EMAIL.matcher(email).matches()) throw new SupportException(400, "BRAND-011", "The support email is not valid.");
        out.put("supportEmail", email);
        String phone = str(in.get("supportPhone")).trim();
        if (!phone.isEmpty() && !PHONE.matcher(phone).matches()) throw new SupportException(400, "BRAND-012", "The support phone may hold digits, spaces, + ( ) and - only.");
        out.put("supportPhone", phone);
        for (String k : List.of("termsUrl", "privacyUrl")) {
            String v = str(in.get(k)).trim();
            if (!v.isEmpty() && !URL.matcher(v).matches()) throw new SupportException(400, "BRAND-013", "Links must start with https://.");
            out.put(k, v);
        }
        Set<String> allowed = new HashSet<>();
        menuOptions().forEach(m -> allowed.add(str(m.get("route"))));
        List<String> hidden = new ArrayList<>();
        if (in.get("hiddenMenu") instanceof Collection<?> c) for (Object o : c) if (allowed.contains(str(o)) && !hidden.contains(str(o))) hidden.add(str(o));
        out.put("hiddenMenu", hidden);
        // Hiding "Powered by TradeRakshak" is the Super Admin's call (a paid option, DECISION 7); others keep what is live.
        boolean keep = live != null && Boolean.TRUE.equals(live.get("hidePoweredBy"));
        out.put("hidePoweredBy", superAdmin ? Boolean.TRUE.equals(in.get("hidePoweredBy")) : keep);
        for (String k : List.of("logoLight", "logoDark", "favicon")) out.put(k, assetRef(in.get(k), inst));
        return out;
    }

    private Long assetRef(Object o, long inst) {
        if (!(o instanceof Number n)) return null;
        Integer found = jdbc.queryForObject("SELECT COUNT(*) FROM brand_asset WHERE id = ? AND COALESCE(institution_id, 1) = ?", Integer.class, n.longValue(), inst);
        return found != null && found > 0 ? n.longValue() : null;
    }

    private static String text(Object o, int max, String label, boolean required) {
        String v = str(o).replaceAll("[\\p{Cntrl}&&[^\n]]", "").trim();
        if (required && v.isEmpty()) throw new SupportException(400, "BRAND-001", label + " is required.");
        if (v.length() > max) throw new SupportException(400, "BRAND-002", label + " may be at most " + max + " characters.");
        if (v.contains("<") || v.contains(">") || v.toLowerCase(Locale.ROOT).contains("javascript:"))
            throw new SupportException(400, "BRAND-003", label + " must be plain text, without < or >.");
        return v;
    }

    /** Everything that must pass before publishing. */
    public Map<String, Object> checks(Map<String, Object> p, long inst) {
        List<String> problems = new ArrayList<>(), notes = new ArrayList<>();
        String primary = str(p.get("primary")), accent = str(p.get("accent"));
        Map<String, Object> inkP = Contrast.ink(primary), inkA = Contrast.ink(accent);
        if (!Boolean.TRUE.equals(inkP.get("passes"))) problems.add("The primary colour is too mid-toned: neither white nor dark text reaches 4.5:1 on it (best " + inkP.get("ratio") + ":1). Choose a darker or lighter shade.");
        else notes.add("Text on the primary colour will be " + ("#FFFFFF".equals(inkP.get("ink")) ? "white" : "dark") + " (" + inkP.get("ratio") + ":1).");
        if (!Boolean.TRUE.equals(inkA.get("passes"))) problems.add("The accent colour is too mid-toned for readable text (best " + inkA.get("ratio") + ":1).");
        if (Contrast.tooCloseToMarket(primary)) problems.add("The primary colour is too close to the fixed up/down/warning colours, which would confuse price signals.");
        if (inst != PLATFORM) {
            String bad = reserved(str(p.get("displayName")) + " " + str(p.get("shortName")));
            if (bad != null) problems.add("The name contains \"" + bad + "\", which imitates the platform, a broker, an exchange or a regulator.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", problems.isEmpty());
        out.put("problems", problems);
        out.put("notes", notes);
        out.put("primary_ink", inkP.get("ink"));
        out.put("accent_ink", inkA.get("ink"));
        return out;
    }

    /** The reserved word found in a name, or null. Short words count only as whole words ("license" is fine, "NSE Academy" is not). */
    static String reserved(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        String squashed = lower.replaceAll("[^a-z0-9]", "");
        for (String r : RESERVED_LONG) if (squashed.contains(r)) return r;
        for (String w : lower.split("[^a-z0-9]+")) if (RESERVED_WORDS.contains(w)) return w;
        return null;
    }

    @Transactional
    public Map<String, Object> publish(User u, long inst, String note) {
        requireEdit(u, inst);
        Map<String, Object> draft = payload(inst, "DRAFT");
        if (draft == null) throw new SupportException(409, "BRAND-020", "There is no draft to publish. Save the brand first.");
        Map<String, Object> c = checks(draft, inst);
        if (!Boolean.TRUE.equals(c.get("ok"))) throw new SupportException(409, "BRAND-021", "Fix these before publishing: " + String.join(" ", castList(c.get("problems"))));
        int no = newVersion(u, inst, draft, note);
        audit.record(u, "BRAND_PUBLISH", "institution", inst, "v" + no, inst, Map.of("version", no));
        return editor(u, inst);
    }

    private int newVersion(User u, long inst, Map<String, Object> p, String note) {
        jdbc.update("UPDATE brand_version SET status = 'ARCHIVED' WHERE COALESCE(institution_id, 1) = ? AND status = 'PUBLISHED'", inst);
        Integer next = jdbc.queryForObject("SELECT COALESCE(MAX(version_no), 0) + 1 FROM brand_version WHERE COALESCE(institution_id, 1) = ?", Integer.class, inst);
        jdbc.update("INSERT INTO brand_version (institution_id, version_no, status, payload, note, created_by, published_by, published_at) VALUES (?,?, 'PUBLISHED', CAST(? AS jsonb), ?, ?, ?, now())",
            inst, next, json(p), note == null ? null : text(note, 200, "Note", false), u.getId(), u.getId());
        return next == null ? 1 : next;
    }

    @Transactional
    public Map<String, Object> rollback(User u, long inst, int versionNo) {
        requireEdit(u, inst);
        Map<String, Object> p = jdbc.queryForList("SELECT payload::text AS p FROM brand_version WHERE COALESCE(institution_id, 1) = ? AND version_no = ? AND version_no > 0", inst, versionNo)
            .stream().findFirst().map(r -> parse(str(r.get("p")))).orElseThrow(() -> new SupportException(404, "BRAND-404", "No such version."));
        if (!Boolean.TRUE.equals(checks(p, inst).get("ok"))) throw new SupportException(409, "BRAND-022", "That version no longer passes today's checks, so it cannot be re-published.");
        int no = newVersion(u, inst, p, "Rollback to v" + versionNo);
        upsertDraft(inst, p, u.getId());
        audit.record(u, "BRAND_ROLLBACK", "institution", inst, "v" + versionNo + " as v" + no, inst, Map.of("from", versionNo, "as", no));
        return editor(u, inst);
    }

    // ── What people see ─────────────────────────────────────────────────────

    /** The brand around a signed-in person: their institute's live brand, else the platform's, else defaults. */
    public Map<String, Object> forUser(User u) {
        long inst = u.getInstitutionId() == null ? PLATFORM : u.getInstitutionId();
        Map<String, Object> p = allowed(inst) ? live(inst) : null;
        if (p == null && inst != PLATFORM) { p = live(PLATFORM); inst = PLATFORM; }
        return view(p == null ? defaults(PLATFORM) : p, inst, p != null);
    }

    /** Before sign-in: the brand for the address the login page was opened on. Never says which institute is unknown. */
    public Map<String, Object> forHost(String host) {
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT).replaceAll(":\\d+$", "").trim();
        Long inst = jdbc.queryForList("SELECT institution_id FROM brand_domain WHERE lower(host) = ? AND status IN ('ACTIVE', 'VERIFIED') LIMIT 1", Long.class, h)
            .stream().findFirst().orElse(PLATFORM);
        Map<String, Object> p = allowed(inst) ? live(inst) : null;
        if (p == null) { p = live(PLATFORM); inst = PLATFORM; }
        return view(p == null ? defaults(PLATFORM) : p, inst, p != null);
    }

    /** Only what the browser needs to draw the brand. The fixed parts are not in it to be overridden. */
    Map<String, Object> view(Map<String, Object> p, long inst, boolean published) {
        Map<String, Object> v = new LinkedHashMap<>();
        for (String k : List.of("displayName", "shortName", "tagline", "primary", "accent", "theme", "loginHeading", "loginText", "supportEmail", "supportPhone",
                "termsUrl", "privacyUrl", "logoLight", "logoDark", "favicon", "hiddenMenu")) v.put(k, p.get(k));
        v.put("primaryInk", Contrast.ink(str(p.get("primary"))).get("ink"));
        v.put("accentInk", Contrast.ink(str(p.get("accent"))).get("ink"));
        v.put("poweredBy", inst == PLATFORM || !Boolean.TRUE.equals(p.get("hidePoweredBy")));
        v.put("institute", inst != PLATFORM);
        v.put("published", published);
        return v;
    }

    /** Hides the modules an institute switched off from its own people's menu. Administrators keep theirs. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> applyTo(Map<String, Object> me, User u) {
        Map<String, Object> brand = forUser(u);
        me.put("brand", brand);
        String role = PermissionService.roleOf(u);
        if (!Set.of("INSTITUTE", "FACILITATOR", "STUDENT").contains(role) || !Boolean.TRUE.equals(brand.get("institute"))) return me;
        Set<String> hidden = new HashSet<>(castList(brand.get("hiddenMenu")));
        if (hidden.isEmpty() || !(me.get("menu") instanceof Collection<?> sections)) return me;
        List<Object> kept = new ArrayList<>();
        for (Object s : sections) {
            Map<String, Object> sec = new LinkedHashMap<>((Map<String, Object>) s);
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map<String, Object> i : (List<Map<String, Object>>) sec.getOrDefault("items", List.of())) if (!hidden.contains(str(i.get("route")))) items.add(i);
            if (items.isEmpty()) continue;
            sec.put("items", items);
            kept.add(sec);
        }
        me.put("menu", kept);
        Object home = me.get("home");
        if (home != null && hidden.contains(str(home)))
            kept.stream().findFirst().ifPresent(s -> me.put("home", ((List<Map<String, Object>>) ((Map<String, Object>) s).get("items")).get(0).get("route")));
        return me;
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    @SuppressWarnings("unchecked")
    static List<String> castList(Object o) { return o instanceof List<?> l ? (List<String>) l.stream().map(String::valueOf).toList() : List.of(); }

    static Map<String, Object> parse(String s) {
        try { return JSON.readValue(s, new TypeReference<LinkedHashMap<String, Object>>() {}); } catch (Exception e) { return new LinkedHashMap<>(); }
    }

    static String json(Object o) {
        try { return JSON.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
