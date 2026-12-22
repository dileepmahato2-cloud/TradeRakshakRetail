package com.traderakshak.service.fnosbt;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Saved configurations and the settings being edited, per login. The prototype kept both in the
 * browser; here they live in {@code fno_sbt_config} and {@code fno_sbt_draft}. The settings are
 * stored as the prototype's own JSON, unchanged, so every setting on the screen round-trips.
 */
@Service
@RequiredArgsConstructor
public class FnoSbtStore {

    private final JdbcTemplate jdbc;

    public List<Map<String, Object>> configs(long owner) {
        return jdbc.queryForList(
            "SELECT id, name, cfg_json AS cfg, (EXTRACT(EPOCH FROM updated_at AT TIME ZONE current_setting('TimeZone')) * 1000)::bigint AS at "
          + "FROM fno_sbt_config WHERE owner_user_id = ? ORDER BY updated_at DESC", owner);
    }

    /** Saves a new configuration. A name already in use gets " 2", " 3" ... as the prototype does. */
    public Map<String, Object> create(long owner, String name, String cfgJson) {
        String base = name == null || name.isBlank() ? "Untitled" : name.trim();
        String n = base;
        for (int k = 2; k < 1000; k++) {
            try {
                Long id = jdbc.queryForObject(
                    "INSERT INTO fno_sbt_config(owner_user_id, name, cfg_json) VALUES (?,?,?) RETURNING id",
                    Long.class, owner, n, cfgJson);
                return Map.of("id", id, "name", n);
            } catch (DuplicateKeyException e) {
                n = base + " " + k;
            }
        }
        throw new IllegalStateException("Too many configurations with that name.");
    }

    /** Overwrites a configuration of this login. False when it is not theirs or is gone. */
    public boolean update(long owner, long id, String name, String cfgJson) {
        return jdbc.update("UPDATE fno_sbt_config SET name = ?, cfg_json = ?, updated_at = NOW() "
            + "WHERE id = ? AND owner_user_id = ?", name, cfgJson, id, owner) > 0;
    }

    public boolean delete(long owner, long id) {
        return jdbc.update("DELETE FROM fno_sbt_config WHERE id = ? AND owner_user_id = ?", id, owner) > 0;
    }

    public Map<String, Object> draft(long owner) {
        List<Map<String, Object>> r = jdbc.queryForList(
            "SELECT cfg_json AS cfg, config_id AS id FROM fno_sbt_draft WHERE owner_user_id = ?", owner);
        return r.isEmpty() ? null : r.get(0);
    }

    public void saveDraft(long owner, Long configId, String cfgJson) {
        Long cid = configId;
        if (cid != null && jdbc.queryForObject("SELECT count(*) FROM fno_sbt_config WHERE id = ? AND owner_user_id = ?",
                Integer.class, cid, owner) == 0) cid = null;
        jdbc.update("INSERT INTO fno_sbt_draft(owner_user_id, config_id, cfg_json, updated_at) VALUES (?,?,?,NOW()) "
            + "ON CONFLICT (owner_user_id) DO UPDATE SET config_id = EXCLUDED.config_id, cfg_json = EXCLUDED.cfg_json, "
            + "updated_at = NOW()", owner, cid, cfgJson);
    }
}
