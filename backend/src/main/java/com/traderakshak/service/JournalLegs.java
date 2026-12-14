package com.traderakshak.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns order legs into positions.
 *
 * <p>A trade placed from the Trading page or brought in by Sync with Broker is stored as one row
 * per order: the buy in one row, the sell in another. A row on its own has no profit or loss. This
 * pairs them first in, first out per instrument, so the equity curve and the journal's totals can
 * value them with the same {@link JournalPnl} formula a typed trade uses.
 *
 * <p>Pure: no database, no prices, no clock.
 */
public final class JournalLegs {

    private JournalLegs() {}

    /** One filled order. {@code quantity} is shares or contracts' units (lots x lot size), only what filled. */
    public record Leg(long id, String segment, boolean buy, LocalDate day, double price, int quantity,
                      double charges, String priceKey, LocalDate expiry, String product) {
        boolean intraday() { return "INTRADAY".equalsIgnoreCase(product); }
        boolean derivative() { return JournalMarketService.isDerivative(segment); }
    }

    /** A position, or the part of one, that one opening leg and at most one closing leg made. */
    public record Piece(JournalPnl.CurveTrade trade, long entryId, Long exitId) {}

    /**
     * @param unmatched quantity of each selling leg whose buy is not in the journal. A share sold
     *                  out of holdings bought elsewhere has no known cost, so it has no known P&L.
     */
    public record Book(List<Piece> pieces, Map<Long, Integer> unmatched) {}

    private static final class Open {
        final Leg leg;
        int left;
        Open(Leg leg, int left) { this.leg = leg; this.left = left; }
    }

    /**
     * @param legs  oldest first
     * @param today an unpaired intraday equity sale from an earlier day was squared off by the broker
     *              at a price nobody recorded; it is reported as unmatched instead of staying open
     */
    public static Book match(List<Leg> legs, LocalDate today) {
        Map<String, List<Open>> book = new HashMap<>();
        List<Piece> pieces = new ArrayList<>();
        Map<Long, Integer> unmatched = new LinkedHashMap<>();
        for (Leg leg : legs) {
            if (leg.quantity() <= 0 || leg.price() <= 0 || leg.day() == null) continue;
            List<Open> open = book.computeIfAbsent(leg.priceKey(), k -> new ArrayList<>());
            int left = leg.quantity();
            while (left > 0) {
                Open o = opposite(open, leg);
                if (o == null) break;
                int q = Math.min(left, o.left);
                pieces.add(new Piece(trade(o.leg, q, leg), o.leg.id(), leg.id()));
                o.left -= q;
                left -= q;
                if (o.left == 0) open.remove(o);
            }
            if (left == 0) continue;
            if (leg.buy() || leg.derivative() || leg.intraday()) open.add(new Open(leg, left));
            else unmatched.merge(leg.id(), left, Integer::sum);
        }
        for (List<Open> open : book.values()) {
            for (Open o : open) {
                Leg l = o.leg;
                if (!l.buy() && !l.derivative() && l.day().isBefore(today)) unmatched.merge(l.id(), o.left, Integer::sum);
                else pieces.add(new Piece(trade(l, o.left, null), l.id(), null));
            }
        }
        return new Book(pieces, unmatched);
    }

    /**
     * The oldest open leg this one closes. Intraday and delivery are separate positions at the
     * broker, so each closes its own kind; only a delivery sale may also close an intraday buy,
     * which is what a position converted to delivery looks like. An intraday equity sale can only
     * be bought back on its own day.
     */
    private static Open opposite(List<Open> open, Leg leg) {
        for (Open o : open) {
            if (o.leg.buy() == leg.buy() || o.leg.intraday() != leg.intraday()) continue;
            if (!o.leg.buy() && !o.leg.derivative() && !o.leg.day().equals(leg.day())) continue;
            return o;
        }
        if (!leg.buy() && !leg.intraday()) for (Open o : open) if (o.leg.buy()) return o;
        return null;
    }

    /** Each leg's charges are shared out by quantity, so every rupee is counted once. */
    private static JournalPnl.CurveTrade trade(Leg entry, int q, Leg exit) {
        double charges = entry.charges() * q / entry.quantity() + (exit == null ? 0 : exit.charges() * q / exit.quantity());
        return new JournalPnl.CurveTrade(entry.id(), "MANUAL", entry.segment(),
            entry.buy() ? JournalPnl.Side.LONG : JournalPnl.Side.SHORT, entry.day(), exit == null ? null : exit.day(),
            entry.price(), exit == null ? null : exit.price(), q, charges, false, entry.priceKey(), entry.expiry(), entry.product());
    }
}
