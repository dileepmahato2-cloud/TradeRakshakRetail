package com.traderakshak.service.qsw;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Telegram message of a Qualified Stocks strategy, in the owner's agreed format. Pure.
 *
 * <p>Every message starts with {@link #DISCLAIMER}. Apart from that sentence, no message may contain
 * Buy, Sell, Target or Stop-loss: {@link #bannedWord} finds one, and such a message is not posted.
 */
public final class QswMessages {

    private QswMessages() {}

    public static final String DISCLAIMER = "This is not a buy or sell call. It is only for education purpose.";
    public static final int PER_MESSAGE = 20;
    static final Pattern BANNED = Pattern.compile("(?i)\\b(buy|buying|sell|selling|target|targets|stop[\\s-]?loss)\\b");
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    public record Line(String name, String symbol, String time, Double price) {}

    /**
     * @return the messages to post, in order; empty when no stock qualified and {@code postWhenEmpty} is off
     */
    public static List<String> parts(LocalDate day, String strategy, List<Line> lines, boolean postWhenEmpty) {
        return parts(day, "Strategy", strategy, lines, postWhenEmpty);
    }

    /** The same format with another heading word: condition-marker alerts say "Rule: <name>". */
    public static List<String> parts(LocalDate day, String label, String strategy, List<Line> lines, boolean postWhenEmpty) {
        String head = DISCLAIMER + "\n\nDate: " + DAY.format(day) + "\n" + label + ": " + strategy;
        if (lines.isEmpty()) return postWhenEmpty ? List.of(head + "\n\nNo stock today") : List.of();
        List<String> out = new ArrayList<>();
        int total = (lines.size() + PER_MESSAGE - 1) / PER_MESSAGE;
        for (int p = 0; p < total; p++) {
            StringBuilder b = new StringBuilder(head);
            if (total > 1) b.append("\nPart ").append(p + 1).append(" of ").append(total);
            for (int i = p * PER_MESSAGE; i < Math.min(lines.size(), (p + 1) * PER_MESSAGE); i++) {
                Line l = lines.get(i);
                b.append("\n\n").append(i + 1).append(") Stock name: ").append(l.name())
                 .append("\n   Symbol: ").append(l.symbol())
                 .append("\n   Time: ").append(l.time()).append(" IST")
                 .append("\n   Price: ").append(l.price() == null ? "not available" : "Rs. " + rupees(l.price()));
            }
            out.add(b.toString());
        }
        return out;
    }

    /** The first banned word in a message outside the disclaimer, or null. */
    public static String bannedWord(String text) {
        if (text == null) return null;
        Matcher m = BANNED.matcher(text.replace(DISCLAIMER, ""));
        return m.find() ? m.group(1) : null;
    }

    /** 1234.5 -> "1,234.50" in Indian grouping (12,34,567.00), as the rest of the app shows money. */
    public static String rupees(double d) {
        DecimalFormatSymbols sym = DecimalFormatSymbols.getInstance(Locale.US);
        String plain = new DecimalFormat("0.00", sym).format(Math.abs(d));
        String whole = plain.substring(0, plain.indexOf('.')), frac = plain.substring(plain.indexOf('.'));
        StringBuilder g = new StringBuilder();
        if (whole.length() <= 3) g.append(whole);
        else {
            String head = whole.substring(0, whole.length() - 3);
            for (int i = 0; i < head.length(); i++) {
                g.append(head.charAt(i));
                if ((head.length() - i - 1) % 2 == 0 && i < head.length() - 1) g.append(',');
            }
            g.append(',').append(whole.substring(whole.length() - 3));
        }
        return (d < 0 ? "-" : "") + g + frac;
    }
}
