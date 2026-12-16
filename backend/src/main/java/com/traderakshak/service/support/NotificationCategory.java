package com.traderakshak.service.support;

import java.util.Locale;

/**
 * Notification categories and their default channels (design v5 12.1). In-app is always on.
 * SMS is offered only where the design allows it (security and plan expiry, India DLT rules).
 */
public enum NotificationCategory {
    SECURITY("Security", true, true, true),          // mandatory: cannot be switched off
    DATA("Data and jobs", false, true, false),
    BROKER("Broker", false, true, false),
    ACCOUNT("Account and plan", false, true, true),
    BRAND("Brand (white label)", false, true, false),
    LIVE_CHECK("Live check", false, false, false),
    COMMISSION("Commission", false, true, false),
    LEARNING("Learning", false, false, false),
    SUPPORT("Support requests", false, true, false);

    public final String label;
    public final boolean mandatory;
    public final boolean emailByDefault;
    public final boolean smsAllowed;

    NotificationCategory(String label, boolean mandatory, boolean emailByDefault, boolean smsAllowed) {
        this.label = label;
        this.mandatory = mandatory;
        this.emailByDefault = emailByDefault;
        this.smsAllowed = smsAllowed;
    }

    /** The category of a notice type, by its prefix. An unknown type is SUPPORT-like: in-app, email by default. */
    public static NotificationCategory of(String type) {
        String t = type == null ? "" : type.toUpperCase(Locale.ROOT);
        if (t.startsWith("SECURITY") || t.startsWith("LOGIN") || t.startsWith("PASSWORD") || t.startsWith("KILL_SWITCH")
            || t.startsWith("TWO_FACTOR")) return SECURITY;
        if (t.startsWith("DATA") || t.startsWith("JOB") || t.startsWith("BACKUP") || t.startsWith("SYNC")) return DATA;
        if (t.startsWith("BROKER")) return BROKER;
        if (t.startsWith("PLAN") || t.startsWith("ACCOUNT") || t.startsWith("SEAT") || t.startsWith("SUBSCRIPTION")) return ACCOUNT;
        if (t.startsWith("BRAND") || t.startsWith("WHITE_LABEL")) return BRAND;
        if (t.startsWith("LIVE")) return LIVE_CHECK;
        if (t.startsWith("DISTRIBUTOR") || t.startsWith("COMMISSION")) return COMMISSION;
        if (t.startsWith("LEARNING")) return LEARNING;
        return SUPPORT;
    }
}
