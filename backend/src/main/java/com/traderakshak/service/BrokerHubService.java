package com.traderakshak.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.SecretCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The generic broker layer (design v5, section 8). The connect form of every broker is drawn from broker_field,
 * so adding a broker is a catalogue row, not a screen. Secret fields are write-only: they are encrypted into
 * secret_vault and no method here ever returns a secret, plain or encrypted — only whether one is stored and when
 * it last changed. Nothing here places an order or suggests one.
 */
@Service
@RequiredArgsConstructor
public class BrokerHubService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_VALUE = 500;

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final AuditLog audit;

    public record Field(String key, String label, String kind, boolean required, String entered, String help, String pattern) {
        boolean secret() { return "SECRET".equals(kind); }
    }

    // ── Catalogue ────────────────────────────────────────────────────────────

    public List<Map<String, Object>> catalogue() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> b : jdbc.queryForList("SELECT code, name, status, login_flow, token_lifetime, static_ip_rule, docs_url "
                + "FROM broker WHERE status <> 'OFF' ORDER BY sort_order")) {
            Map<String, Object> m = new LinkedHashMap<>(b);
            m.put("fields", fields((String) b.get("code")).stream().map(f -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("key", f.key()); x.put("label", f.label()); x.put("kind", f.kind()); x.put("required", f.required());
                x.put("entered", f.entered()); x.put("help", f.help());
                return x;
            }).toList());
            out.add(m);
        }
        return out;
    }

    List<Field> fields(String broker) {
        return jdbc.query("SELECT field_key, label, kind, required, entered, help, pattern FROM broker_field WHERE broker_code = ? ORDER BY sort_order",
            (r, i) -> new Field(r.getString(1), r.getString(2), r.getString(3), r.getBoolean(4), r.getString(5), r.getString(6), r.getString(7)), broker);
    }

    // ── A login's connections ────────────────────────────────────────────────

    public List<Map<String, Object>> mine(User u) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : jdbc.queryForList("SELECT c.id, c.broker_code, b.name AS broker_name, b.status AS broker_status, c.label, "
                + "c.field_values::text AS field_values, c.status, c.last_test_at, c.last_test_message, c.token_expires_at, c.static_ip, "
                + "c.legacy_credential_id, c.updated_at, b.static_ip_rule FROM broker_connection c JOIN broker b ON b.code = c.broker_code "
                + "WHERE c.user_id = ? AND c.deleted_at IS NULL ORDER BY c.id", u.getId())) {
            out.add(view(c));
        }
        return out;
    }

    private Map<String, Object> view(Map<String, Object> c) {
        long id = ((Number) c.get("id")).longValue();
        String broker = (String) c.get("broker_code");
        Map<String, Object> values = parse((String) c.get("field_values"));
        Map<String, Timestamp> stored = new HashMap<>();
        for (Map<String, Object> s : jdbc.queryForList("SELECT field_key, updated_at FROM secret_vault WHERE connection_id = ?", id))
            stored.put((String) s.get("field_key"), (Timestamp) s.get("updated_at"));
        boolean legacy = c.get("legacy_credential_id") != null;
        List<Map<String, Object>> fields = new ArrayList<>();
        for (Field f : fields(broker)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", f.key()); m.put("label", f.label()); m.put("kind", f.kind()); m.put("required", f.required());
            m.put("entered", f.entered()); m.put("help", f.help());
            if (f.secret()) {
                // Never the value: only whether one is stored. Dhan's secrets stay in the Dhan store for now.
                if (legacy) { m.put("stored", legacySecretStored(((Number) c.get("legacy_credential_id")).longValue(), f.key())); m.put("store", "DHAN"); }
                else { m.put("stored", stored.containsKey(f.key())); m.put("changed_at", stored.get(f.key())); }
            } else {
                m.put("value", values.get(f.key()));
            }
            fields.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("broker", broker);
        out.put("broker_name", c.get("broker_name"));
        out.put("adapter", "ACTIVE".equals(c.get("broker_status")));
        out.put("label", c.get("label"));
        out.put("fields", fields);
        out.put("health", health((String) c.get("status"), (Timestamp) c.get("token_expires_at"), "ACTIVE".equals(c.get("broker_status"))));
        out.put("status", c.get("status"));
        out.put("last_test_at", c.get("last_test_at"));
        out.put("last_test_message", c.get("last_test_message"));
        out.put("token_expires_at", c.get("token_expires_at"));
        out.put("static_ip", c.get("static_ip"));
        out.put("static_ip_rule", c.get("static_ip_rule"));
        out.put("legacy", legacy);
        return out;
    }

    /** One health word for the chip; the screen adds a symbol so colour is never the only signal. */
    static String health(String status, Timestamp expires, boolean adapter) {
        if ("PAUSED".equals(status)) return "PAUSED";
        if (expires != null && expires.toLocalDateTime().isBefore(LocalDateTime.now())) return "EXPIRED";
        if ("INCOMPLETE".equals(status)) return "INCOMPLETE";
        if ("FAILED".equals(status)) return "FAILED";
        if ("OK".equals(status)) return adapter ? "OK" : "READY";
        return "NOT_TESTED";
    }

    private boolean legacySecretStored(long credentialId, String field) {
        String column = switch (field) {
            case "access_token" -> "access_token_enc";
            case "pin" -> "dhan_pin_enc";
            case "totp_secret" -> "totp_secret_enc";
            default -> null;
        };
        if (column == null) return false;
        // The column name comes from the fixed switch above, never from the caller.
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM broker_credentials WHERE id = ? AND COALESCE(" + column + ", '') <> ''",
            Integer.class, credentialId);
        return n != null && n > 0;
    }

    @Transactional
    public Map<String, Object> create(User u, String broker, String label, Map<String, String> input) {
        Map<String, Object> b = jdbc.queryForList("SELECT code, status FROM broker WHERE code = ? AND status <> 'OFF'", broker)
            .stream().findFirst().orElseThrow(() -> new TradeRakshakException("BRK-404", "Unknown broker."));
        if ("DHAN".equals(b.get("code")))
            throw new TradeRakshakException("BRK-010", "Dhan is connected from the Broker screen, which makes its daily token. It then shows here.");
        List<Field> fields = fields(broker);
        Map<String, String> clean = check(fields, input, true);
        String values = toJson(nonSecret(fields, clean));
        Long id = jdbc.queryForObject("INSERT INTO broker_connection (user_id, institution_id, broker_code, label, field_values, status) "
            + "VALUES (?, ?, ?, ?, CAST(? AS jsonb), 'NOT_TESTED') RETURNING id", Long.class,
            u.getId(), u.getInstitutionId(), broker, label == null || label.isBlank() ? null : label.trim(), values);
        for (Field f : fields) if (f.secret() && clean.get(f.key()) != null) putSecret(id, f.key(), clean.get(f.key()), u.getId());
        audit.record(u, "BROKER_CONNECTION_ADDED", "BROKER_CONNECTION", id, broker, u.getInstitutionId(),
            Map.of("broker", broker, "fields", clean.keySet()));   // field names only, never values
        return Map.of("id", id);
    }

    /** Replaces one secret. The old one is overwritten, not kept. */
    @Transactional
    public void replaceSecret(User u, long id, String field, String value) {
        Map<String, Object> c = own(u, id);
        if (c.get("legacy_credential_id") != null)
            throw new TradeRakshakException("BRK-011", "Dhan secrets are changed on the Broker screen for now.");
        Field f = fields((String) c.get("broker_code")).stream().filter(x -> x.key().equals(field) && x.secret()).findFirst()
            .orElseThrow(() -> new TradeRakshakException("BRK-012", "That is not a secret field of this broker."));
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) throw new TradeRakshakException("BRK-013", f.label() + " cannot be empty.");
        if (v.length() > MAX_VALUE) throw new TradeRakshakException("BRK-014", f.label() + " is too long.");
        if (f.pattern() != null && !Pattern.matches(f.pattern(), v)) throw new TradeRakshakException("BRK-015", f.label() + " does not look right.");
        putSecret(id, field, v, u.getId());
        jdbc.update("UPDATE broker_connection SET status = 'NOT_TESTED', updated_at = now() WHERE id = ?", id);
        audit.record(u, "BROKER_SECRET_REPLACED", "BROKER_CONNECTION", id, (String) c.get("broker_code"), u.getInstitutionId(), Map.of("field", field));
    }

    @Transactional
    public void updateValues(User u, long id, String label, Map<String, String> input) {
        Map<String, Object> c = own(u, id);
        if (c.get("legacy_credential_id") != null) throw new TradeRakshakException("BRK-011", "Dhan details are changed on the Broker screen for now.");
        List<Field> fields = fields((String) c.get("broker_code"));
        List<Field> plain = fields.stream().filter(f -> !f.secret()).toList();
        Map<String, String> clean = check(plain, input, true);
        jdbc.update("UPDATE broker_connection SET label = ?, field_values = CAST(? AS jsonb), status = 'NOT_TESTED', updated_at = now() WHERE id = ?",
            label == null || label.isBlank() ? null : label.trim(), toJson(clean), id);
        audit.record(u, "BROKER_CONNECTION_EDITED", "BROKER_CONNECTION", id, (String) c.get("broker_code"), u.getInstitutionId(), Map.of("fields", clean.keySet()));
    }

    /** The static IP registered with the broker (exchange rule for API orders). Empty clears it. */
    @Transactional
    public void setStaticIp(User u, long id, String ip) {
        Map<String, Object> c = own(u, id);
        String v = ip == null ? "" : ip.trim();
        if (!v.isEmpty() && !validPublicIp(v)) throw new TradeRakshakException("BRK-020", "Enter a public IPv4 or IPv6 address, e.g. 203.0.113.10.");
        jdbc.update("UPDATE broker_connection SET static_ip = ?, updated_at = now() WHERE id = ?", v.isEmpty() ? null : v, id);
        audit.record(u, "BROKER_STATIC_IP", "BROKER_CONNECTION", id, (String) c.get("broker_code"), u.getInstitutionId(), Map.of("static_ip", v));
    }

    static boolean validPublicIp(String v) {
        boolean v4 = v.matches("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$");
        boolean v6 = !v4 && v.contains(":") && v.matches("^[0-9A-Fa-f:]{2,39}$");
        if (!v4 && !v6) return false;
        try {
            InetAddress a = InetAddress.getByName(v);   // literal only: no lookup happens for an address
            return !(a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isMulticastAddress());
        } catch (Exception e) { return false; }
    }

    /**
     * Test: for a broker with an adapter (Dhan) the caller runs the adapter's own check and passes the result to
     * {@link #recordTest}; for a connect-only broker this checks that every required field is present.
     */
    @Transactional
    public Map<String, Object> testConnectOnly(User u, long id) {
        Map<String, Object> c = own(u, id);
        String broker = (String) c.get("broker_code");
        Map<String, Object> values = parse(String.valueOf(c.get("field_values")));
        Set<String> secrets = new HashSet<>(jdbc.queryForList("SELECT field_key FROM secret_vault WHERE connection_id = ?", String.class, id));
        List<String> missing = new ArrayList<>();
        for (Field f : fields(broker)) {
            boolean has = f.secret() ? secrets.contains(f.key()) : values.get(f.key()) != null && !String.valueOf(values.get(f.key())).isBlank();
            if (f.required() && !has) missing.add(f.label());
        }
        if ("GROWW".equals(broker) && !secrets.contains("api_secret") && !secrets.contains("totp_secret")) missing.add("API secret or TOTP secret");
        boolean ok = missing.isEmpty();
        String msg = ok ? "All details are present. A live check needs the " + broker.replace('_', ' ') + " adapter, which is not built yet."
                        : "Missing: " + String.join(", ", missing) + ".";
        recordTest(id, ok ? "OK" : "INCOMPLETE", msg, null);
        return Map.of("ok", ok, "message", msg, "health", ok ? "READY" : "INCOMPLETE");
    }

    public void recordTest(long id, String status, String message, LocalDateTime tokenExpires) {
        jdbc.update("UPDATE broker_connection SET status = ?, last_test_at = now(), last_test_message = ?, "
            + "token_expires_at = COALESCE(?, token_expires_at), updated_at = now() WHERE id = ?",
            status, message == null ? null : message.length() > 400 ? message.substring(0, 400) : message,
            tokenExpires == null ? null : Timestamp.valueOf(tokenExpires), id);
    }

    @Transactional
    public void remove(User u, long id) {
        Map<String, Object> c = own(u, id);
        if (c.get("legacy_credential_id") != null) throw new TradeRakshakException("BRK-011", "Remove a Dhan connection from the Broker screen.");
        jdbc.update("DELETE FROM secret_vault WHERE connection_id = ?", id);
        jdbc.update("UPDATE broker_connection SET deleted_at = now(), status = 'PAUSED', field_values = '{}'::jsonb WHERE id = ?", id);
        audit.record(u, "BROKER_CONNECTION_REMOVED", "BROKER_CONNECTION", id, (String) c.get("broker_code"), u.getInstitutionId(), Map.of());
    }

    /** The Dhan credential row behind a migrated connection, for the adapter's check. */
    public Long legacyCredential(User u, long id) {
        Object v = own(u, id).get("legacy_credential_id");
        return v == null ? null : ((Number) v).longValue();
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Map<String, Object> own(User u, long id) {
        return jdbc.queryForList("SELECT id, broker_code, field_values::text AS field_values, legacy_credential_id FROM broker_connection "
                + "WHERE id = ? AND user_id = ? AND deleted_at IS NULL", id, u.getId())
            .stream().findFirst().orElseThrow(() -> new TradeRakshakException("BRK-404", "No such connection."));
    }

    private void putSecret(long connectionId, String field, String plain, Long by) {
        jdbc.update("INSERT INTO secret_vault (connection_id, field_key, ciphertext, updated_by) VALUES (?,?,?,?) "
            + "ON CONFLICT (connection_id, field_key) DO UPDATE SET ciphertext = EXCLUDED.ciphertext, updated_at = now(), updated_by = EXCLUDED.updated_by",
            connectionId, field, cipher.encrypt(plain), by);
    }

    /** Checks each value against its field: required, length and pattern. Unknown keys are refused. */
    static Map<String, String> check(List<Field> fields, Map<String, String> input, boolean requireAll) {
        Map<String, String> in = input == null ? Map.of() : input;
        Set<String> known = new HashSet<>();
        Map<String, String> out = new LinkedHashMap<>();
        for (Field f : fields) {
            known.add(f.key());
            String v = in.get(f.key()) == null ? null : in.get(f.key()).trim();
            if (v == null || v.isEmpty()) {
                if (f.required() && requireAll) throw new TradeRakshakException("BRK-013", f.label() + " is required.");
                continue;
            }
            if (v.length() > MAX_VALUE) throw new TradeRakshakException("BRK-014", f.label() + " is too long.");
            if (f.pattern() != null && !Pattern.matches(f.pattern(), v)) throw new TradeRakshakException("BRK-015", f.label() + " does not look right.");
            out.put(f.key(), v);
        }
        for (String k : in.keySet()) if (!known.contains(k)) throw new TradeRakshakException("BRK-016", "Unknown field: " + k);
        return out;
    }

    private static Map<String, String> nonSecret(List<Field> fields, Map<String, String> values) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Field f : fields) if (!f.secret() && values.get(f.key()) != null) out.put(f.key(), values.get(f.key()));
        return out;
    }

    private static Map<String, Object> parse(String json) {
        try { return json == null || json.isBlank() || "null".equals(json) ? Map.of() : JSON.readValue(json, new TypeReference<>() {}); }
        catch (Exception e) { return Map.of(); }
    }

    private static String toJson(Object o) {
        try { return JSON.writeValueAsString(o); } catch (Exception e) { return "{}"; }
    }
}
