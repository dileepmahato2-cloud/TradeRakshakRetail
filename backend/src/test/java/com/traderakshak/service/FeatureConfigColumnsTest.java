package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A feature check reads its row by position. It used to run {@code SELECT *}, so the positions were
 * whatever order the table happened to have - and that order had moved, leaving the check reading
 * the group name where it wanted the on/off switch. It never showed, because the table held no row
 * and a missing row returns "allowed" before the first of those reads. The first row ever stored
 * broke every feature check at once, and with it the menu every screen hangs off.
 *
 * <p>These tests pin each position to the column it must name. They fail the build if the two drift
 * apart again, which is cheaper than finding out from an empty menu.
 */
class FeatureConfigColumnsTest {

    @Test
    @DisplayName("every position names the column the check expects there")
    void eachPositionNamesItsColumn() {
        assertEquals("feature_key",         FeatureConfigService.columnAt(FeatureConfigService.C_KEY));
        assertEquals("feature_name",        FeatureConfigService.columnAt(FeatureConfigService.C_NAME));
        assertEquals("is_enabled",          FeatureConfigService.columnAt(FeatureConfigService.C_ENABLED));
        assertEquals("schedule_restricted", FeatureConfigService.columnAt(FeatureConfigService.C_SCHEDULED));
        assertEquals("allowed_start_time",  FeatureConfigService.columnAt(FeatureConfigService.C_START));
        assertEquals("allowed_end_time",    FeatureConfigService.columnAt(FeatureConfigService.C_END));
        assertEquals("allowed_days",        FeatureConfigService.columnAt(FeatureConfigService.C_DAYS));
        assertEquals("timezone",            FeatureConfigService.columnAt(FeatureConfigService.C_TZ));
        assertEquals("blocked_message",     FeatureConfigService.columnAt(FeatureConfigService.C_MESSAGE));
        assertEquals("min_plan",            FeatureConfigService.columnAt(FeatureConfigService.C_MIN_PLAN));
        assertEquals("allowed_roles",       FeatureConfigService.columnAt(FeatureConfigService.C_ROLES));
        assertEquals("http_status",         FeatureConfigService.columnAt(FeatureConfigService.C_HTTP_STATUS));
    }

    @Test
    @DisplayName("the two integer columns are the ones read as numbers")
    void theNumericReadsLandOnIntegerColumns() {
        // These two are cast to Number. Reading a text column here is what threw, and the throw
        // escaped as a failed /access/me, which is why no menu loaded.
        assertEquals("is_enabled",          FeatureConfigService.columnAt(FeatureConfigService.C_ENABLED));
        assertEquals("schedule_restricted", FeatureConfigService.columnAt(FeatureConfigService.C_SCHEDULED));
        assertEquals("http_status",         FeatureConfigService.columnAt(FeatureConfigService.C_HTTP_STATUS));
    }

    @Test
    @DisplayName("no position reads a column the table orders differently")
    void feature_groupIsNeverReadByPosition() {
        // feature_group sits fourth in the table and is not read at all. Naming the columns is what
        // keeps a column added or moved later from shifting every read after it.
        for (int i = FeatureConfigService.C_KEY; i <= FeatureConfigService.C_HTTP_STATUS; i++)
            assertEquals(false, "feature_group".equals(FeatureConfigService.columnAt(i)),
                "position " + i + " must not land on feature_group");
    }
}
