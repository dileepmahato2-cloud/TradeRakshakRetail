package com.traderakshak.config;

/**
 * The only pages the application shows inside a frame of its own: the F&amp;O Volume > Short Selling
 * Strategy Backtesting screen (assets/fno-short-backtest), which runs the owner's prototype in a frame so
 * its page code stays apart from the rest of the app. They may be framed by this site only
 * ({@code frame-ancestors 'self'}, {@code X-Frame-Options: SAMEORIGIN}); every other page still refuses
 * all framing.
 */
public final class FramedPages {

    private static final String PREFIX = "/assets/fno-short-backtest/";

    private FramedPages() {}

    public static boolean isFramed(String uri) {
        return uri != null && uri.startsWith(PREFIX) && !uri.contains("..");
    }

    /** The page's Content-Security-Policy: same-site framing for the framed pages, unchanged for the rest. */
    public static String policy(String uri, String csp) {
        return isFramed(uri) ? csp.replace("frame-ancestors 'none'", "frame-ancestors 'self'") : csp;
    }
}
