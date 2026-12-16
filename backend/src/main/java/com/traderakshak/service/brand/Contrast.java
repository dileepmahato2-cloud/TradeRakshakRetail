package com.traderakshak.service.brand;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** WCAG 2 contrast. The contrast guard picks white or dark ink for a brand colour, or reports that neither reads at 4.5:1. */
public final class Contrast {
    private Contrast() {}

    public static final String WHITE = "#FFFFFF", DARK = "#0F172A";
    /** The fixed market colours (design 19.1): teal-green up, red down, amber warning. A brand may not imitate them. */
    static final List<String> MARKET = List.of("#14B8A6", "#DC2626", "#F59E0B");

    static double channel(int c) {
        double s = c / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    public static double luminance(String hex) {
        int r = Integer.parseInt(hex.substring(1, 3), 16), g = Integer.parseInt(hex.substring(3, 5), 16), b = Integer.parseInt(hex.substring(5, 7), 16);
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
    }

    public static double ratio(String a, String b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** {ink, ratio, passes}: the readable text colour on {@code bg}. */
    public static Map<String, Object> ink(String bg) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (bg == null || !BrandService.HEX.matcher(bg).matches()) { m.put("ink", WHITE); m.put("ratio", 0.0); m.put("passes", false); return m; }
        double w = ratio(bg, WHITE), d = ratio(bg, DARK);
        boolean white = w >= d;
        double best = Math.round((white ? w : d) * 100) / 100.0;
        m.put("ink", white ? WHITE : DARK);
        m.put("ratio", best);
        m.put("passes", best >= 4.5);
        return m;
    }

    /** True when the colour is within a small RGB distance of a market colour. */
    public static boolean tooCloseToMarket(String hex) {
        if (hex == null || !BrandService.HEX.matcher(hex).matches()) return false;
        for (String m : MARKET) {
            int dr = Integer.parseInt(hex.substring(1, 3), 16) - Integer.parseInt(m.substring(1, 3), 16);
            int dg = Integer.parseInt(hex.substring(3, 5), 16) - Integer.parseInt(m.substring(3, 5), 16);
            int db = Integer.parseInt(hex.substring(5, 7), 16) - Integer.parseInt(m.substring(5, 7), 16);
            if (Math.sqrt(dr * dr + dg * dg + db * db) < 40) return true;
        }
        return false;
    }
}
