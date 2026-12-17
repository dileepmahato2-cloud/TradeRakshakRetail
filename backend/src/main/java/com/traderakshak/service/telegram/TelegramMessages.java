package com.traderakshak.service.telegram;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The text of every Telegram message, in one place, with no database or clock, so the format can be
 * tested and the preview on the screen is built by the same code as the real post.
 *
 * <p>Rules (owner, 2026-12-17): the opening note first; the stock details never contain the words
 * Buy, Sell, Target or Stop-loss; at most {@value #PER_MESSAGE} stocks per message; price and time are
 * the data time of that price.
 */
public final class TelegramMessages {

    public static final int PER_MESSAGE = 20;
    public static final String DEFAULT_NOTE = "This is not a buy or sell call. It is only for education purpose.";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    /** Words that may not appear in the stock details (the opening note is the owner's own text). */
    private static final Pattern BANNED = Pattern.compile("(?i)\\b(buy|sell|target|stop[\\s-]?loss)\\b");

    private TelegramMessages() {}

    /** One stock in the daily alert. price null = no price was stored; it is said so, never guessed. */
    public record StockLine(String name, String symbol, String time, Double price) {}

    /** One stock in the weekly report. close null = no close stored on or before the Friday. */
    public record WeeklyLine(String name, String symbol, LocalDate alertDate, Double alertPrice,
                             Double close, LocalDate closeDate) {
        public Double returnPct() {
            if (alertPrice == null || close == null || alertPrice <= 0) return null;
            return Math.round((close - alertPrice) / alertPrice * 10000.0) / 100.0;
        }
    }

    public static String day(LocalDate d) { return d == null ? "-" : d.format(DAY); }

    public static String price(Double p) {
        if (p == null || p <= 0) return "not available";
        // Indian grouping (1,23,456.50); the JDK's en-IN format groups in thousands.
        String s = String.format(Locale.ROOT, "%.2f", p);
        String whole = s.substring(0, s.indexOf('.')), frac = s.substring(s.indexOf('.'));
        if (whole.length() > 3) {
            String last3 = whole.substring(whole.length() - 3);
            StringBuilder head = new StringBuilder(whole.substring(0, whole.length() - 3));
            for (int i = head.length() - 2; i > 0; i -= 2) head.insert(i, ',');
            whole = head + "," + last3;
        }
        return "Rs. " + whole + frac;
    }

    public static boolean hasBannedWord(String s) { return s != null && BANNED.matcher(s).find(); }

    /** A company name with a banned word in it is shown by its symbol instead. */
    static String name(String name, String symbol) {
        String n = name == null || name.isBlank() ? symbol : name.trim();
        return hasBannedWord(n) ? symbol : n;
    }

    static String note(String note) {
        return note == null || note.isBlank() ? DEFAULT_NOTE : note.trim();
    }

    public static String test(String note) {
        return note(note) + "\n\nTest message from TradeRakshak. If you can read this, alerts reach this chat.";
    }

    /**
     * The daily alert, one string per Telegram message. Empty when no stock qualified and
     * {@code postWhenEmpty} is off: nothing is posted.
     */
    public static List<String> daily(String note, LocalDate day, List<StockLine> stocks, boolean postWhenEmpty) {
        String head = note(note) + "\n\nDate: " + day(day);
        if (stocks == null || stocks.isEmpty()) return postWhenEmpty ? List.of(head + "\n\nNo stock today") : List.of();
        List<String> out = new ArrayList<>();
        int parts = (stocks.size() + PER_MESSAGE - 1) / PER_MESSAGE;
        for (int p = 0; p < parts; p++) {
            StringBuilder b = new StringBuilder(head);
            if (parts > 1) b.append("\n(Part ").append(p + 1).append(" of ").append(parts).append(')');
            for (int i = p * PER_MESSAGE; i < Math.min(stocks.size(), (p + 1) * PER_MESSAGE); i++) {
                StockLine s = stocks.get(i);
                b.append("\n\n").append(i + 1).append(") Stock name: ").append(name(s.name(), s.symbol()))
                 .append("\n   Symbol: ").append(s.symbol())
                 .append("\n   Time: ").append(s.time() == null || s.time().isBlank() ? "not available" : s.time() + " IST")
                 .append("\n   Price: ").append(price(s.price()));
            }
            out.add(b.toString());
        }
        return out;
    }

    /**
     * The weekly report: every stock alerted in the week, positive and negative alike, and a total
     * line on the last message.
     */
    public static List<String> weekly(String note, LocalDate weekFrom, LocalDate weekTo, LocalDate friday,
                                      List<WeeklyLine> stocks, boolean postWhenEmpty) {
        String head = note(note) + "\n\nWeekly report: alerts of " + day(weekFrom) + " to " + day(weekTo)
            + "\nFriday close: " + day(friday);
        if (stocks == null || stocks.isEmpty()) return postWhenEmpty ? List.of(head + "\n\nNo stock was alerted that week.") : List.of();
        int pos = 0, neg = 0, flat = 0, none = 0;
        for (WeeklyLine w : stocks) {
            Double r = w.returnPct();
            if (r == null) none++; else if (r > 0) pos++; else if (r < 0) neg++; else flat++;
        }
        List<String> out = new ArrayList<>();
        int parts = (stocks.size() + PER_MESSAGE - 1) / PER_MESSAGE;
        for (int p = 0; p < parts; p++) {
            StringBuilder b = new StringBuilder(head);
            if (parts > 1) b.append("\n(Part ").append(p + 1).append(" of ").append(parts).append(')');
            for (int i = p * PER_MESSAGE; i < Math.min(stocks.size(), (p + 1) * PER_MESSAGE); i++) {
                WeeklyLine w = stocks.get(i);
                Double r = w.returnPct();
                b.append("\n\n").append(i + 1).append(") Stock name: ").append(name(w.name(), w.symbol()))
                 .append("\n   Symbol: ").append(w.symbol())
                 .append("\n   Alert date: ").append(day(w.alertDate()))
                 .append("\n   Alert price: ").append(price(w.alertPrice()))
                 .append("\n   Friday close: ").append(price(w.close()));
                // A holiday Friday, or a close not stored yet: say which day the close is from.
                if (w.close() != null && w.closeDate() != null && !w.closeDate().equals(friday))
                    b.append(" (").append(day(w.closeDate())).append(')');
                b.append("\n   Return: ").append(r == null ? "not available" : (r > 0 ? "+" : "") + String.format(Locale.ROOT, "%.2f", r) + "%");
            }
            if (p == parts - 1) {
                b.append("\n\nTotal: ").append(stocks.size()).append(stocks.size() == 1 ? " stock" : " stocks")
                 .append(" | Positive: ").append(pos).append(" | Negative: ").append(neg);
                if (flat > 0) b.append(" | Unchanged: ").append(flat);
                if (none > 0) b.append(" | Not available: ").append(none);
            }
            out.add(b.toString());
        }
        return out;
    }
}
