package com.traderakshak.service.support;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NotificationDeliveryServiceTest {

    private static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");
    private static Instant ist(String t) { return ZonedDateTime.parse("2026-12-16T" + t + "+05:30[Asia/Kolkata]").toInstant(); }
    private static Map<String, Object> quiet(String from, String to) {
        return Map.of("quiet_hours_enabled", 1, "quiet_start_time", from, "quiet_end_time", to);
    }

    @Test
    void quietHoursAcrossMidnightHoldUntilMorning() {
        assertEquals(ist("07:00").plusSeconds(86400), NotificationDeliveryService.afterQuietHours(quiet("22:00", "07:00"), ist("23:30")));
        assertEquals(ist("07:00"), NotificationDeliveryService.afterQuietHours(quiet("22:00", "07:00"), ist("02:00")));
        assertEquals(ist("12:00"), NotificationDeliveryService.afterQuietHours(quiet("22:00", "07:00"), ist("12:00")));
    }

    @Test
    void quietHoursInsideOneDayAndSwitchedOff() {
        assertEquals(ist("14:00"), NotificationDeliveryService.afterQuietHours(quiet("13:00", "14:00"), ist("13:15")));
        assertEquals(ist("14:00"), NotificationDeliveryService.afterQuietHours(quiet("13:00", "14:00"), ist("14:00")));
        assertEquals(ist("13:15"), NotificationDeliveryService.afterQuietHours(Map.of("quiet_hours_enabled", 0, "quiet_start_time", "13:00", "quiet_end_time", "14:00"), ist("13:15")));
        assertEquals(ist("13:15"), NotificationDeliveryService.afterQuietHours(Map.of(), ist("13:15")));
    }

    @Test
    void categoriesFollowTheNoticeType() {
        assertEquals(NotificationCategory.SECURITY, NotificationCategory.of("SECURITY_PASSWORD_CHANGED"));
        assertEquals(NotificationCategory.BROKER, NotificationCategory.of("BROKER_STOPPED"));
        assertEquals(NotificationCategory.COMMISSION, NotificationCategory.of("DISTRIBUTOR_STATEMENT"));
        assertEquals(NotificationCategory.LEARNING, NotificationCategory.of("LEARNING_CLASS"));
        assertEquals(NotificationCategory.SUPPORT, NotificationCategory.of("ISSUE_NEW"));
        assertTrue(NotificationCategory.SECURITY.mandatory);
        assertFalse(NotificationCategory.LEARNING.emailByDefault);
    }
}
