package com.traderakshak.service.fnobt;

import com.traderakshak.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saved configurations: save, duplicate, edit, delete, and read back for a run.
 *
 * <p>A configuration belongs to the login that made it. Reads and writes are filtered by owner in
 * the query itself rather than checked afterwards, so a configuration this login does not own
 * answers "not found" instead of leaking that it exists.
 *
 * <p>Parameters are stored as rows, not columns: the brief lets conditions and settings be added
 * from the screen, and a column per setting would need a migration for each new one.
 */
@Service
public class FnoBtConfigService {

    @PersistenceContext
    private EntityManager em;

    // ─────────────────────────────────────────────────────────────────────── read

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> list(User user) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, name, COALESCE(description,''), is_default, created_at, updated_at "
          + "FROM fno_bt_config WHERE owner_user_id = :uid ORDER BY updated_at DESC")
            .setParameter("uid", user.getId()).getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", num(r[0]));
            m.put("name", str(r[1]));
            m.put("description", str(r[2]));
            m.put("isDefault", Boolean.TRUE.equals(r[3]));
            m.put("createdAt", str(r[4]));
            m.put("updatedAt", str(r[5]));
            out.add(m);
        }
        return out;
    }

    /** One configuration with its parameters and rules, or null when this login does not own it. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> read(User user, long id) {
        List<Object[]> head = em.createNativeQuery(
            "SELECT id, name, COALESCE(description,'') FROM fno_bt_config "
          + "WHERE id = :id AND owner_user_id = :uid")
            .setParameter("id", id).setParameter("uid", user.getId()).getResultList();
        if (head.isEmpty()) return null;
        Object[] h = head.get(0);

        Map<String, String> params = new LinkedHashMap<>(FnoBtParams.defaults());
        List<Object[]> prows = em.createNativeQuery(
            "SELECT param_key, COALESCE(param_value,'') FROM fno_bt_config_param WHERE config_id = :id")
            .setParameter("id", id).getResultList();
        for (Object[] p : prows) params.put(str(p[0]), str(p[1]));

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", num(h[0]));
        m.put("name", str(h[1]));
        m.put("description", str(h[2]));
        m.put("params", params);
        m.put("rules", rules(id));
        return m;
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> rules(long configId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, side, left_operand, operator, COALESCE(right_operand,''), level_value, guard_level, "
          + "group_no, any_of, sort_order, enabled, COALESCE(label,'') "
          + "FROM fno_bt_condition WHERE config_id = :id ORDER BY side, sort_order, id")
            .setParameter("id", configId).getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", num(r[0]));
            m.put("side", str(r[1]));
            m.put("left", str(r[2]));
            m.put("operator", str(r[3]));
            m.put("right", str(r[4]));
            m.put("level", r[5] == null ? null : ((Number) r[5]).doubleValue());
            m.put("guard", r[6] == null ? null : ((Number) r[6]).doubleValue());
            m.put("group", r[7] == null ? 0 : ((Number) r[7]).intValue());
            m.put("anyOf", Boolean.TRUE.equals(r[8]));
            m.put("sortOrder", r[9] == null ? 0 : ((Number) r[9]).intValue());
            m.put("enabled", Boolean.TRUE.equals(r[10]));
            m.put("label", str(r[11]));
            out.add(m);
        }
        return out;
    }

    /** The configuration as the engine takes it. Null when this login does not own it. */
    public FnoBtConfig load(User user, long id) {
        Map<String, Object> raw = read(user, id);
        if (raw == null) return null;
        return toEngineConfig(raw);
    }

    @SuppressWarnings("unchecked")
    public FnoBtConfig toEngineConfig(Map<String, Object> raw) {
        FnoBtConfig cfg = FnoBtConfig.withDefaults();
        Object p = raw.get("params");
        if (p instanceof Map<?, ?> pm) pm.forEach((k, v) -> cfg.put(String.valueOf(k), v == null ? null : String.valueOf(v)));
        Object rs = raw.get("rules");
        if (rs instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> r)) continue;
                cfg.addRule(new FnoBtConfig.Rule(
                    s(r.get("side")), s(r.get("left")), s(r.get("operator")), s(r.get("right")),
                    d(r.get("level")), d(r.get("guard")),
                    r.get("group") instanceof Number n ? n.intValue() : 0,
                    Boolean.TRUE.equals(r.get("anyOf")),
                    !Boolean.FALSE.equals(r.get("enabled")),
                    s(r.get("label"))));
            }
        }
        return cfg;
    }

    // ────────────────────────────────────────────────────────────────────── write

    @Transactional
    public long save(User user, Long id, String name, String description,
                     Map<String, String> params, List<Map<String, Object>> rules) {
        String clean = name == null || name.isBlank() ? "Untitled study" : name.trim();
        long configId;
        if (id == null) {
            configId = ((Number) em.createNativeQuery(
                "INSERT INTO fno_bt_config(owner_user_id, name, description) VALUES(:uid, :n, :d) RETURNING id")
                .setParameter("uid", user.getId()).setParameter("n", clean)
                .setParameter("d", description == null ? "" : description)
                .getSingleResult()).longValue();
        } else {
            int touched = em.createNativeQuery(
                "UPDATE fno_bt_config SET name = :n, description = :d, updated_at = NOW() "
              + "WHERE id = :id AND owner_user_id = :uid")
                .setParameter("n", clean).setParameter("d", description == null ? "" : description)
                .setParameter("id", id).setParameter("uid", user.getId()).executeUpdate();
            if (touched == 0) return -1;                 // not this login's to edit
            configId = id;
            em.createNativeQuery("DELETE FROM fno_bt_config_param WHERE config_id = :id")
                .setParameter("id", configId).executeUpdate();
            em.createNativeQuery("DELETE FROM fno_bt_condition WHERE config_id = :id")
                .setParameter("id", configId).executeUpdate();
        }

        if (params != null) {
            for (Map.Entry<String, String> e : params.entrySet()) {
                FnoBtParams.Param def = FnoBtParams.get(e.getKey());
                if (def == null) continue;               // an unknown key is dropped, not stored
                em.createNativeQuery(
                    "INSERT INTO fno_bt_config_param(config_id, param_key, param_value, data_type) "
                  + "VALUES(:id, :k, :v, :t)")
                    .setParameter("id", configId).setParameter("k", e.getKey())
                    .setParameter("v", e.getValue() == null ? "" : e.getValue())
                    .setParameter("t", def.type().equals("OP") || def.type().equals("REF")
                        || def.type().equals("TF") || def.type().equals("SIZING")
                        || def.type().equals("OPENON") ? "STRING" : def.type())
                    .executeUpdate();
            }
        }

        if (rules != null) {
            int order = 0;
            for (Map<String, Object> r : rules) {
                em.createNativeQuery(
                    "INSERT INTO fno_bt_condition(config_id, side, left_operand, operator, right_operand, "
                  + "level_value, guard_level, group_no, any_of, sort_order, enabled, label) "
                  + "VALUES(:id, :side, :l, :op, :r, :lv, :g, :grp, :any, :so, :en, :lab)")
                    .setParameter("id", configId)
                    .setParameter("side", s(r.get("side")).isEmpty() ? "OPEN" : s(r.get("side")))
                    .setParameter("l", s(r.get("left")).isEmpty() ? "K" : s(r.get("left")))
                    .setParameter("op", s(r.get("operator")).isEmpty() ? "CROSSES_BELOW" : s(r.get("operator")))
                    .setParameter("r", s(r.get("right")))
                    .setParameter("lv", d(r.get("level")))
                    .setParameter("g", d(r.get("guard")))
                    .setParameter("grp", r.get("group") instanceof Number n ? n.intValue() : 0)
                    .setParameter("any", Boolean.TRUE.equals(r.get("anyOf")))
                    .setParameter("so", order++)
                    .setParameter("en", !Boolean.FALSE.equals(r.get("enabled")))
                    .setParameter("lab", s(r.get("label")))
                    .executeUpdate();
            }
        }
        return configId;
    }

    /** A copy under a new name, so the original's saved runs keep pointing at what they ran. */
    @Transactional
    public long duplicate(User user, long id, String newName) {
        Map<String, Object> raw = read(user, id);
        if (raw == null) return -1;
        @SuppressWarnings("unchecked") Map<String, String> params = (Map<String, String>) raw.get("params");
        @SuppressWarnings("unchecked") List<Map<String, Object>> rules = (List<Map<String, Object>>) raw.get("rules");
        String name = newName == null || newName.isBlank()
            ? String.valueOf(raw.get("name")) + " (copy)" : newName.trim();
        return save(user, null, name, String.valueOf(raw.getOrDefault("description", "")), params, rules);
    }

    /** Deletes the configuration and its rules. Runs keep their snapshot and survive. */
    @Transactional
    public boolean delete(User user, long id) {
        return em.createNativeQuery("DELETE FROM fno_bt_config WHERE id = :id AND owner_user_id = :uid")
            .setParameter("id", id).setParameter("uid", user.getId()).executeUpdate() > 0;
    }

    // ───────────────────────────────────────────────────────────────────── helpers

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static String s(Object o)   { return o == null ? "" : String.valueOf(o).trim(); }
    private static Long num(Object o)   { return o == null ? null : ((Number) o).longValue(); }
    private static Double d(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o).trim()); } catch (RuntimeException e) { return null; }
    }
}
