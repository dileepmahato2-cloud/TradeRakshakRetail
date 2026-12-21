package com.traderakshak.security;

import com.traderakshak.entity.User;
import com.traderakshak.service.FeatureConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The switch behind the ten stub screens - the ones whose whole body is a raw JSON dump. See
 * docs/enhancement/stub-screens.md.
 *
 * <p>Two things must both be true before one of those screens opens: the login must hold
 * {@code dev.view} (V139 grants it to SUPER_ADMIN alone) and this switch must be on. The
 * permission is the real gate, because it fails closed - a database without V139 has granted it to
 * nobody. The switch fails OPEN by itself, since {@link FeatureConfigService#checkFeature} allows a
 * key it cannot find, so it is never relied on alone.
 */
@Component
@RequiredArgsConstructor
public class DeveloperPreviewFlag {

    public static final String KEY = "dev_preview_screens";

    private final FeatureConfigService features;

    /**
     * Merges this switch into the access answer's feature map rather than replacing it:
     * {@link StrategyBuilderFlag} puts an immutable single-entry map there, and overwriting it
     * would take the Strategy Builder away from every open browser.
     */
    public Map<String, Object> addTo(Map<String, Object> me, User user) {
        Map<String, Object> flags = new LinkedHashMap<>();
        if (me.get("features") instanceof Map<?, ?> existing)
            existing.forEach((k, v) -> flags.put(String.valueOf(k), v));
        flags.put(KEY, features.checkFeature(KEY, user).isAllowed());
        me.put("features", flags);
        return me;
    }
}
