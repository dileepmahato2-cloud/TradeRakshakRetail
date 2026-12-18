package com.traderakshak.service.insights;

/** How personal details appear in Application Insights lists and exports. Full values only in the user detail view. */
public final class Mask {
    private Mask() {}

    /** Full name for a viewer who may open users; otherwise initials only ("D. M."). */
    public static String name(String s, boolean full) {
        if (s == null || s.isBlank()) return s;
        if (full) return s;
        StringBuilder b = new StringBuilder();
        for (String p : s.trim().split("[\\s@._-]+")) if (!p.isEmpty()) b.append(b.length() == 0 ? "" : " ").append(Character.toUpperCase(p.charAt(0))).append('.');
        return b.toString();
    }

    /** 9812345210 → 98xxxxx210. Fewer than 6 digits shows nothing readable. */
    public static String mobile(String s) {
        if (s == null || s.isBlank()) return s;
        String d = s.replaceAll("\\D", "");
        if (d.length() > 10) d = d.substring(d.length() - 10);
        if (d.length() < 6) return "xxxxxx";
        return d.substring(0, 2) + "x".repeat(d.length() - 5) + d.substring(d.length() - 3);
    }

    /** dileep@example.com → dxxx@example.com */
    public static String email(String s) {
        if (s == null || s.isBlank()) return s;
        int at = s.indexOf('@');
        if (at <= 0) return "xxx";
        return s.charAt(0) + "xxx" + s.substring(at);
    }

    /** 10.20.30.40 → 10.20.x.x */
    public static String ip(String s) {
        if (s == null || s.isBlank()) return s;
        String[] p = s.split("\\.");
        if (p.length == 4) return p[0] + "." + p[1] + ".x.x";
        int c = s.indexOf(':');
        return c > 0 ? s.substring(0, c) + ":x" : "x";
    }
}
