package com.traderakshak.service.chart;

import java.util.regex.Pattern;

/**
 * Words the Chart never shows in text a user writes (drawing notes, layout names, later marker
 * labels): the platform is for education, so nothing on a chart may read as a trading call.
 */
public final class ChartWords {

    private ChartWords() {}

    public static final String MESSAGE = "This word is not allowed. This platform is for education only.";

    private static final Pattern FORBIDDEN = Pattern.compile(
        "(?<![a-z])(buy|buys|buying|sell|sells|selling|long|short|bull|bulls|bullish|bear|bears|bearish|"
            + "targets?|stop[\\s_-]*loss(es)?|sl|entry|entries|exit|exits|signals?)(?![a-z])",
        Pattern.CASE_INSENSITIVE);

    public static boolean allowed(String text) {
        return text == null || !FORBIDDEN.matcher(text).find();
    }

    /** Throws the platform's message when the text holds a forbidden word. */
    public static void check(String text) {
        if (!allowed(text)) throw new IllegalArgumentException(MESSAGE);
    }
}
