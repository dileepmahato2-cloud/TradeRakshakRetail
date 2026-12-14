package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Trade Journal: one record of every trade, whatever produced it.
 *
 * <p><b>Why this exists as one service.</b> There were two journals. {@code trading_journal} is
 * strategy-aware and carries mode, stop-loss, target, charges, exit reason and the broker response;
 * {@code trade_journal} is a plain manual log behind a separate screen. Two journals means a
 * question like "what did I make this month" has two answers, and the specification asks for one
 * journal holding paper, real, manual, automated, stop-loss and trailing-stop exits alike.
 *
 * <p>{@code trading_journal} is the system of record, because it already has the fields. The older
 * table is read, never written: nothing historical is lost, and nothing new lands there to widen
 * the split. The union is what the screen shows.
 *
 * <p><b>Charges are computed here, not accepted from the caller.</b> Section 9 asks for brokerage
 * to be auto-calculated, and a manual entry is exactly where a hand-typed zero does most damage -
 * it is the one trade nobody cross-checks against a contract note.
 */
@Service
public class TradeJournalService {

    private static final Logger log = LoggerFactory.getLogger(TradeJournalService.class);

    /** The strategy key the broker importer stamps on rows it creates. */
    static final String BROKER_IMPORT_KEY = "broker_import";

    /**
     * How a trade came to exist: System, Manual or External Broker.
     *
     * <p>Derived rather than stored. Every writer already records who placed the trade - the
     * journal through {@code is_manual}, the simulator through {@code paper_trades.source} - and
     * the importer already stamps its own {@code strategy_key}. A fourth column holding the same
     * fact would be a second source of truth that can drift from the first, and on a financial
     * record a disagreement about who placed a trade is worse than a slightly longer expression.
     */
    static String originOf(boolean isManual, String strategyKey) {
        if (BROKER_IMPORT_KEY.equalsIgnoreCase(strategyKey == null ? "" : strategyKey.trim())) {
            return "EXTERNAL";
        }
        return isManual ? "MANUAL" : "SYSTEM";
    }

    /**
     * REAL or PAPER - never guessed.
     *
     * <p>A row with no mode recorded returns UNKNOWN rather than defaulting to PAPER. Defaulting
     * would quietly file a trade whose account nobody knows under "paper money", which is the
     * safe-sounding half of a distinction the specification requires be kept exact.
     */
    static String accountOf(String tradingMode) {
        String m = tradingMode == null ? "" : tradingMode.trim().toUpperCase(Locale.ROOT);
        if (m.equals("REAL") || m.equals("LIVE")) return "REAL";
        if (m.equals("PAPER") || m.equals("DEMO") || m.equals("VIRTUAL")) return "PAPER";
        return "UNKNOWN";
    }

    /** Human wording for the pair, so the screen and the CSV agree on one vocabulary. */
    static String originLabel(String origin) {
        return switch (origin == null ? "" : origin) {
            case "SYSTEM" -> "System Trade";
            case "MANUAL" -> "Manual Trade";
            case "EXTERNAL" -> "External Broker Trade";
            default -> "Unclassified";
        };
    }

    static String accountLabel(String account) {
        return switch (account == null ? "" : account) {
            case "REAL" -> "Real Trade";
            case "PAPER" -> "Paper Trade";
            default -> "Unclassified";
        };
    }

    @PersistenceContext
    private EntityManager em;

    private final BrokerageCalculator charges;
    private final StockTrackerService tracker;
    private final TransactionTemplate tx;
    private final JournalMarketService market;
    /** A provider: the curve reads the journal's tables, and must not be built in a cycle with it. */
    private final org.springframework.beans.factory.ObjectProvider<EquityCurveService> curve;

    public TradeJournalService(BrokerageCalculator charges, StockTrackerService tracker,
                               TransactionTemplate tx, JournalMarketService market,
                               org.springframework.beans.factory.ObjectProvider<EquityCurveService> curve) {
        this.charges = charges;
        this.tracker = tracker;
        this.tx = tx;
        this.market = market;
        this.curve = curve;
    }

    // ===================================================================== read

    /**
     * Every journal row for a user, newest first, filterable.
     *
     * @param source ALL, SYSTEM (strategy-generated) or MANUAL. Section 9 requires manual trades
     *               to stay distinguishable from system-generated ones, so this is a filter rather
     *               than a merged blur.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> list(Long userId, String from, String to, String symbol,
                                    String strategy, String mode, String source,
                                    String status, int limit) {
        return list(userId, from, to, symbol, strategy, mode, source, status, null, null, limit);
    }

    /**
     * @param segment  EQUITY, FUTURES or OPTIONS (blank = all)
     * @param position OPEN, CLOSED or EXPIRED - the position, apart from the order status
     */
    public Map<String, Object> list(Long userId, String from, String to, String symbol,
                                    String strategy, String mode, String source,
                                    String status, String segment, String position, int limit) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            StringBuilder w = new StringBuilder(" WHERE user_id=?");
            List<Object> p = new ArrayList<>();
            p.add(userId);
            // The trade's own date - the day it was entered, as typed - not the day the row was keyed in.
            if (notBlank(from))     { w.append(" AND SUBSTRING(COALESCE(NULLIF(signal_at,''),created_at),1,10) >= ?"); p.add(from); }
            if (notBlank(to))       { w.append(" AND SUBSTRING(COALESCE(NULLIF(signal_at,''),created_at),1,10) <= ?"); p.add(to); }
            if (notBlank(symbol))   { w.append(" AND (UPPER(symbol) LIKE ? OR UPPER(COALESCE(instrument_label,'')) LIKE ?)");
                                      p.add("%" + symbol.toUpperCase(Locale.ROOT) + "%"); p.add("%" + symbol.toUpperCase(Locale.ROOT) + "%"); }
            if (notBlank(segment))  { w.append(" AND UPPER(COALESCE(segment,'EQUITY'))=?"); p.add(segment.trim().toUpperCase(Locale.ROOT)); }
            if (notBlank(position)) {
                w.append(" AND (CASE WHEN UPPER(COALESCE(position_status,''))<>'' THEN UPPER(position_status) "
                       + "WHEN COALESCE(sell_price,0)>0 OR UPPER(COALESCE(trade_status,''))='CLOSED' THEN 'CLOSED' ELSE 'OPEN' END)=?");
                p.add(position.trim().toUpperCase(Locale.ROOT));
            }
            if (notBlank(strategy)) { w.append(" AND strategy_key=?"); p.add(strategy); }
            // Account filter. Mapped through accountOf rather than compared to the raw column,
            // because the codebase writes LIVE as well as REAL and DEMO as well as PAPER, and a
            // literal comparison silently drops whichever spelling the filter did not name.
            if (notBlank(mode)) {
                String acct = accountOf(mode);
                if ("REAL".equals(acct))  w.append(" AND UPPER(COALESCE(trading_mode,'')) IN ('REAL','LIVE')");
                else if ("PAPER".equals(acct)) w.append(" AND UPPER(COALESCE(trading_mode,'')) IN ('PAPER','DEMO','VIRTUAL')");
                else w.append(" AND COALESCE(TRIM(trading_mode),'') = ''");
            }
            if (notBlank(status))   { w.append(" AND UPPER(COALESCE(trade_status,'PLACED'))=?"); p.add(status.toUpperCase(Locale.ROOT)); }

            // Origin filter, the other half of the classification matrix. EXTERNAL is the case
            // that was missing entirely: a broker import is written with is_manual=1, so under the
            // old two-way test it was indistinguishable from a hand-typed entry.
            String src = source == null ? "" : source.trim().toUpperCase(Locale.ROOT);
            String notImport = " AND LOWER(COALESCE(strategy_key,'')) <> '" + BROKER_IMPORT_KEY + "'";
            switch (src) {
                case "SYSTEM"   -> w.append(" AND COALESCE(is_manual,0)=0").append(notImport);
                case "MANUAL"   -> w.append(" AND COALESCE(is_manual,0)=1").append(notImport);
                case "EXTERNAL" -> w.append(" AND LOWER(COALESCE(strategy_key,'')) = '")
                                    .append(BROKER_IMPORT_KEY).append("'");
                default -> { /* ALL, or nothing asked for */ }
            }

            var q = em.createNativeQuery(
                "SELECT id,trade_ref,symbol,sector,strategy_key,strategy_name,trading_mode,trade_type,"
              + "quantity,buy_price,sell_price,stop_loss,trailing_stop_loss,target_price,"
              + "capital_utilized,brokerage_charges,gross_pnl,net_profit_loss,exit_reason,outcome,"
              + "COALESCE(trade_status,'PLACED'),COALESCE(filled_qty,0),COALESCE(pending_qty,0),"
              + "broker_order_id,signal_at,order_placed_at,executed_at,created_at,"
              + "COALESCE(is_manual,0),system_remarks,user_remarks,charges_breakdown,"
              + "COALESCE(product_type,'DELIVERY'),"
              + "UPPER(COALESCE(segment,'EQUITY')),UPPER(COALESCE(instrument_type,'EQ')),COALESCE(position_side,'LONG'),"
              + "expiry_date,strike,COALESCE(lot_size,1),COALESCE(lots,quantity),COALESCE(instrument_label,symbol),"
              + "UPPER(COALESCE(position_status,'')),UPPER(COALESCE(charges_source,'')),strategy_tag "
              + "FROM trading_journal" + w + " ORDER BY id DESC LIMIT " + Math.max(1, Math.min(limit, 2000)));
            for (int i = 0; i < p.size(); i++) q.setParameter(i + 1, p.get(i));
            for (Object[] r : (List<Object[]>) q.getResultList()) rows.add(map(r, "trading_journal"));

            // The older table, read-only. Only when nothing narrower than the user is being asked
            // for - its rows carry no strategy, mode or status, so applying those filters to them
            // would silently drop every legacy row and make a filtered view look emptier than the
            // data is.
            // Legacy rows carry no strategy, mode, status or origin, so ANY narrowing filter must
            // exclude them rather than silently drop them and make a filtered view look emptier
            // than the data is.
            boolean legacyApplicable = !notBlank(strategy) && !notBlank(mode) && !notBlank(status)
                                    && !notBlank(segment) && !notBlank(position)
                                    && (src.isEmpty() || "ALL".equals(src));
            if (legacyApplicable) rows.addAll(legacyRows(userId, from, to, symbol, limit));

            // Simulated trades. These were missing from the journal altogether: the automation
            // engine and the manual paper path both write to paper_trades, nothing copied them
            // across, and this service read only the two journal tables - so a System/Paper trade
            // could exist and never appear. Verified on the live database, where a closed
            // automated paper trade in JLHL sat in paper_trades with no journal row anywhere.
            //
            // Read here rather than duplicated into trading_journal on write: paper_trades is the
            // master record for a simulated position, and a second copy is a second set of
            // figures that can disagree about what the position cost.
            // Simulated positions are equity, and are open or closed - never expired.
            boolean paperApplicable = (!notBlank(segment) || "EQUITY".equalsIgnoreCase(segment.trim()))
                && (!notBlank(position) || !"EXPIRED".equalsIgnoreCase(position.trim()));
            if (paperApplicable) {
                String paperStatus = notBlank(position) ? position : status;
                rows.addAll(paperTradeRows(userId, from, to, symbol, strategy, mode, src, paperStatus, limit));
            }

            // Orders are one row per buy and one per sell: give each row the profit or loss the
            // equity curve gives it, so the totals above the table and the curve agree.
            pairOrderRows(userId, rows);

            // Mark open positions to market.
            //
            // Without this an open trade showed a stored gross and net of 0 and a 0.00% return,
            // because those columns are only written when a position CLOSES - so four live
            // positions read as flat and priceless while the prices sat in the database. "Not
            // updated" was exactly right: nothing was updating them, because nothing was meant to
            // until the exit.
            markOpenRowsToMarket(rows);

            rows.sort((a, b) -> String.valueOf(b.get("createdAt"))
                                      .compareTo(String.valueOf(a.get("createdAt"))));

            out.put("success", true);
            out.put("rows", rows);
            out.put("count", rows.size());
            out.put("analytics", analytics(rows));
            // The same figures split by account, and a flag saying when the headline above is a
            // mixture. Real and paper money must never be added into one "Net P&L": the total is
            // the right answer for a view filtered to one account and a misleading one otherwise,
            // so the split is always available and the mixing is always stated.
            out.put("analyticsByAccount", analyticsByAccount(rows));
            out.put("classificationMatrix", classificationMatrix(rows));
            out.put("mixesAccounts", analyticsByAccount(rows).size() > 1);
            out.put("strategies", distinct("strategy_key", userId));
            out.put("note", "One journal. trading_journal is the system of record; the older "
                + "trade_journal is read for history and never written to.");
        } catch (Exception e) {
            log.warn("[TradeJournal] List failed: {}", e.getMessage());
            out.put("success", false);
            out.put("rows", rows);
            out.put("message", "Could not read the journal: " + e.getMessage());
        }
        return out;
    }

    /**
     * Profit and loss for the rows that are orders rather than positions (real orders placed here
     * and broker imports), from the same buy/sell pairing the equity curve reads.
     *
     * <p>The realised figure goes on the row that closed the position; the row that opened it keeps
     * only the quantity still open, which is then marked to market. Before this every buy order was
     * marked at its full quantity even after it was sold, and the sale itself showed nothing.
     *
     * <p>Two kinds of row carry no money and are flagged so no total counts them: an order that
     * never filled, and a paper order, whose position is already listed from paper_trades.
     */
    private void pairOrderRows(Long userId, List<Map<String, Object>> rows) {
        Map<Long, Map<String, Object>> orders = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            if (!"trading_journal".equals(r.get("source"))) continue;
            boolean imported = "EXTERNAL".equals(r.get("tradeOrigin"));
            if (Boolean.TRUE.equals(r.get("isManual")) && !imported) continue;      // a typed position
            if (!"REAL".equals(r.get("accountType"))) { r.put("mirrored", true); r.put("orderRow", true); continue; }
            r.put("orderRow", true);
            r.put("openQty", 0);
            r.put("grossPnl", 0.0);
            r.put("netPnl", 0.0);
            r.put("returnPct", 0.0);
            orders.put(((Number) r.get("id")).longValue(), r);
        }
        EquityCurveService c = curve == null ? null : curve.getIfAvailable();
        if (orders.isEmpty() || c == null) return;
        JournalLegs.Book book = c.legBook(userId);
        Map<Long, double[]> closed = new LinkedHashMap<>();      // closing row -> gross, net, entry value, quantity
        for (JournalLegs.Piece p : book.pieces()) {
            JournalPnl.CurveTrade t = p.trade();
            Map<String, Object> opening = orders.get(p.entryId());
            if (opening != null) {
                opening.put("side", t.side().name());
                opening.put("filled", true);
                opening.put("entryPrice", t.entryPrice());
                opening.put("entryDate", t.entryDate().toString());
                if (t.exitDate() != null) opening.put("lastExit", t.exitDate().toString());
                if (t.exitDate() == null) {
                    opening.put("openQty", (int) num(opening.get("openQty")) + t.quantity());
                    opening.put("openCharges", num(opening.get("openCharges")) + t.charges());
                }
            }
            // Settled at expiry: nobody sent a closing order, so the opening row carries the result.
            Long at = t.exitDate() == null ? null : p.exitId() != null ? p.exitId() : Long.valueOf(p.entryId());
            if (at == null || !orders.containsKey(at)) continue;
            double[] sum = closed.computeIfAbsent(at, k -> new double[4]);
            sum[0] += JournalPnl.gross(t.side(), t.entryPrice(), t.exitPrice(), t.quantity());
            sum[1] += JournalPnl.closedPnl(t);
            sum[2] += t.entryPrice() * t.quantity();
            sum[3] += t.quantity();
            Map<String, Object> r = orders.get(at);
            r.put("filled", true);
            r.put("closesPosition", true);
            r.put("side", t.side().name());
            if (p.exitId() == null) r.put("positionStatus", "EXPIRED");
            r.put("exitDate", t.exitDate().toString());
            r.put("exitPrice", t.exitPrice());
            if (p.exitId() != null && !r.containsKey("pairedEntry")) {        // oldest buy first
                r.put("pairedEntry", true);
                r.put("entryDate", t.entryDate().toString());
            }
        }
        closed.forEach((id, s) -> {
            Map<String, Object> r = orders.get(id);
            r.put("grossPnl", round(s[0]));
            r.put("netPnl", round(s[1]));
            r.put("returnPct", s[2] > 0 ? round(s[1] / s[2] * 100) : 0);
            if (s[3] > 0) r.put("entryPrice", round(s[2] / s[3]));           // the average of the buys it closed
        });
        book.unmatched().forEach((id, q) -> {
            Map<String, Object> r = orders.get(id);
            if (r == null) return;
            r.put("filled", true);
            r.put("unmatchedQty", q);
            r.put("pnlNote", q + " sold without a matching buy in this journal, so the profit or loss on "
                + (q == 1 ? "it is" : "them is") + " not known.");
        });
        for (Map<String, Object> r : orders.values()) {
            boolean open = num(r.get("openQty")) > 0;
            if (!open && r.get("exitDate") == null) r.put("exitDate", r.get("lastExit"));
            if (open) r.put("positionStatus", "OPEN");
            else if (Boolean.TRUE.equals(r.get("filled")) && !"EXPIRED".equals(r.get("positionStatus"))) r.put("positionStatus", "CLOSED");
        }
    }

    /**
     * Simulated positions, mapped into the journal's own row shape.
     *
     * <p>Read-only. {@code paper_trades} stays the master record for a simulated position; this
     * presents it alongside the real ones so "every trade the system generated" is actually true
     * of what the journal shows.
     *
     * <p>Classification comes from the table's own columns: {@code source} says who placed it
     * (AUTO is the scheduled engine, MANUAL a person), and the account is always PAPER unless the
     * row explicitly says otherwise. Nothing here is inferred from a strategy name.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> paperTradeRows(Long userId, String from, String to,
                                                     String symbol, String strategy, String mode,
                                                     String src, String status, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();

        // A paper trade is never a real one and never an external broker trade, so a filter
        // asking for either of those excludes this source entirely.
        if (notBlank(mode) && !"PAPER".equals(accountOf(mode))) return out;
        if ("EXTERNAL".equals(src)) return out;

        try {
            StringBuilder w = new StringBuilder(" WHERE user_id=?");
            List<Object> p = new ArrayList<>();
            p.add(userId);
            if (notBlank(from))     { w.append(" AND COALESCE(exit_date,entry_date) >= ?"); p.add(from); }
            if (notBlank(to))       { w.append(" AND COALESCE(exit_date,entry_date) <= ?"); p.add(to); }
            if (notBlank(symbol))   { w.append(" AND UPPER(symbol) LIKE ?"); p.add("%" + symbol.toUpperCase(Locale.ROOT) + "%"); }
            if (notBlank(strategy)) { w.append(" AND strategy_key=?"); p.add(strategy); }
            // AUTO is a System trade, anything else a Manual one.
            if ("SYSTEM".equals(src)) w.append(" AND UPPER(COALESCE(source,'AUTO'))='AUTO'");
            if ("MANUAL".equals(src)) w.append(" AND UPPER(COALESCE(source,'AUTO'))<>'AUTO'");
            if (notBlank(status)) {
                String st = status.toUpperCase(Locale.ROOT);
                if ("CLOSED".equals(st) || "FILLED".equals(st)) w.append(" AND LOWER(COALESCE(status,''))='closed'");
                else if ("OPEN".equals(st)) w.append(" AND LOWER(COALESCE(status,''))='open'");
                else return out;   // PLACED, REJECTED and the rest do not exist for a simulation
            }

            var q = em.createNativeQuery(
                "SELECT id,trade_id,symbol,sector,strategy_key,qty,entry_price,exit_price,"
              + "stop_loss,trailing_sl_level,target,COALESCE(total_charges,0),"
              + "COALESCE(gross_pnl,0),COALESCE(pnl,0),COALESCE(pnl_pct,0),status,entry_date,"
              + "exit_date,exit_reason,COALESCE(source,'AUTO'),COALESCE(trade_mode,'virtual'),"
              + "exit_type,signal_id,automation_config "
              + "FROM paper_trades" + w + " ORDER BY id DESC LIMIT " + Math.max(1, Math.min(limit, 2000)));
            for (int i = 0; i < p.size(); i++) q.setParameter(i + 1, p.get(i));

            for (Object[] r : (List<Object[]>) q.getResultList()) {
                boolean closed = "closed".equalsIgnoreCase(str(r[15]));
                boolean manual = !"AUTO".equalsIgnoreCase(str(r[19]));
                String account = accountOf(str(r[20]));
                if ("UNKNOWN".equals(account)) account = "PAPER";   // the table's whole purpose

                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r[0]);
                m.put("tradeRef", str(r[1]));
                m.put("symbol", str(r[2]));
                m.put("sector", str(r[3]));
                m.put("strategyKey", str(r[4]));
                m.put("strategyName", str(r[4]).isBlank() ? "Simulated trade" : str(r[4]));
                m.put("tradingMode", account);
                m.put("tradeType", closed ? "SELL" : "BUY");
                m.put("quantity", (int) num(r[5]));
                m.put("buyPrice", num(r[6]));
                m.put("sellPrice", num(r[7]));
                m.put("stopLoss", num(r[8]));
                m.put("trailingStopLoss", num(r[9]));
                m.put("targetPrice", num(r[10]));
                m.put("capitalUtilized", round(num(r[6]) * num(r[5])));
                m.put("charges", num(r[11]));
                m.put("grossPnl", num(r[12]));
                m.put("netPnl", num(r[13]));
                m.put("returnPct", num(r[14]));
                m.put("tradeStatus", closed ? "CLOSED" : "OPEN");
                m.put("filledQty", (int) num(r[5]));
                m.put("pendingQty", 0);
                m.put("entryDate", str(r[16]));
                m.put("exitDate", str(r[17]));
                m.put("createdAt", str(r[16]));
                m.put("exitReason", str(r[18]));
                m.put("outcome", closed ? (num(r[13]) > 0 ? "Win" : num(r[13]) < 0 ? "Loss" : "Scratch")
                                        : "Open Trade");
                m.put("isManual", manual);
                // No broker order exists for a simulated fill, and saying so is the point: an
                // empty order id on a paper row is correct, not missing data.
                m.put("brokerOrderId", "");
                m.put("productType", "DELIVERY");
                // The settings the engine was running under when it placed this. Absent
                // on a manual simulation, which had no automation configuration.
                // Index 23: automation_config is the last column of the SELECT, after signal_id.
                // It was read from 22 and so returned the signal id, which is blank far more
                // often than not - the column looked empty rather than wrong.
                m.put("automationConfig", str(r[23]).isBlank() ? null : str(r[23]));
                m.put("systemRemarks", "Simulated fill. Nothing was sent to the broker.");
                m.put("userRemarks", "");
                m.put("legacy", false);
                m.put("source", "paper_trades");
                m.put("simulated", true);
                classify(m, originOf(manual, str(r[4])), account);
                out.add(m);
            }
        } catch (Exception e) {
            log.warn("[TradeJournal] Simulated trades could not be read: {}", e.getMessage());
        }
        return out;
    }

    /** Stamp the classification pair and its wording onto a row, in one place for every source. */
    private static void classify(Map<String, Object> m, String origin, String account) {
        m.put("tradeOrigin", origin);
        m.put("tradeTypeLabel", originLabel(origin));
        m.put("accountType", account);
        m.put("accountTypeLabel", accountLabel(account));
        m.put("classification", originLabel(origin) + " / " + accountLabel(account));
        String exec = executionStatusOf(str(m.get("tradeStatus")));
        m.put("executionStatus", exec);
        m.put("executionStatusLabel", executionStatusLabel(exec));
    }

    /**
     * The stored trade status expressed in section 8's execution vocabulary.
     *
     * <p>Mapped rather than migrated. The stored values (PLACED, OPEN, FILLED, PARTIAL, CLOSED,
     * REJECTED, CANCELLED, EXPIRED) are written by several services and read by others, and
     * rewriting them in the database to match a new vocabulary would change existing records and
     * every query that matches on them. The requirement is that a clear execution status be
     * reported, and that is what this does.
     *
     * <p>Two of the eight states are not reachable from stored data today: SCHEDULED, which
     * describes an order waiting for its buy time, and SIGNAL_CONFIRMED, which lives in
     * {@code strategy_signals} rather than in the journal. They are part of the vocabulary so a
     * caller can rely on the full set, and are reported honestly as absent rather than faked by
     * mapping some other state onto them.
     */
    static String executionStatusOf(String tradeStatus) {
        String st = tradeStatus == null ? "" : tradeStatus.trim().toUpperCase(Locale.ROOT);
        return switch (st) {
            case "SCHEDULED"                    -> "SCHEDULED";
            case "SIGNAL_CONFIRMED", "SIGNAL"   -> "SIGNAL_CONFIRMED";
            case "PLACED", "SUBMITTED", "PENDING" -> "ORDER_SUBMITTED";
            case "PARTIAL", "PARTIALLY_FILLED"  -> "PARTIALLY_FILLED";
            // An open position is one whose entry actually filled, so it is Executed - not
            // pending. Saying otherwise would report money as uncommitted while it is in a stock.
            case "FILLED", "EXECUTED", "CLOSED", "OPEN" -> "EXECUTED";
            case "REJECTED"                     -> "REJECTED";
            case "CANCELLED", "CANCELED"        -> "CANCELLED";
            case "FAILED", "EXPIRED"            -> "FAILED";
            default -> "";
        };
    }

    static String executionStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "SCHEDULED"        -> "Scheduled";
            case "SIGNAL_CONFIRMED" -> "Signal Confirmed";
            case "ORDER_SUBMITTED"  -> "Order Submitted";
            case "PARTIALLY_FILLED" -> "Partially Filled";
            case "EXECUTED"         -> "Executed";
            case "REJECTED"         -> "Rejected";
            case "CANCELLED"        -> "Cancelled";
            case "FAILED"           -> "Failed";
            default -> "Unknown";
        };
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> legacyRows(Long userId, String from, String to,
                                                 String symbol, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            StringBuilder w = new StringBuilder(" WHERE user_id=?");
            List<Object> p = new ArrayList<>();
            p.add(userId);
            if (notBlank(from))   { w.append(" AND COALESCE(sale_date,trade_date) >= ?"); p.add(from); }
            if (notBlank(to))     { w.append(" AND COALESCE(sale_date,trade_date) <= ?"); p.add(to); }
            if (notBlank(symbol)) { w.append(" AND UPPER(symbol) LIKE ?"); p.add("%" + symbol.toUpperCase(Locale.ROOT) + "%"); }
            var q = em.createNativeQuery(
                "SELECT id,trade_id,symbol,sector,trade_source,trade_date,purchase_price,qty_buy,"
              + "sale_date,sell_price,qty_sell,brokerage_est,gross_pnl,net_pnl,return_pct,"
              + "result_status,entry_remark,closing_remark,created_at "
              + "FROM trade_journal" + w + " ORDER BY id DESC LIMIT " + Math.max(1, Math.min(limit, 2000)));
            for (int i = 0; i < p.size(); i++) q.setParameter(i + 1, p.get(i));
            for (Object[] r : (List<Object[]>) q.getResultList()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r[0]);
                m.put("tradeRef", str(r[1]).isBlank() ? "LEGACY-" + str(r[0]) : str(r[1]));
                m.put("symbol", str(r[2]));
                m.put("sector", str(r[3]));
                m.put("strategyKey", "");
                m.put("strategyName", str(r[4]).isBlank() ? "Legacy entry" : str(r[4]));
                // Not "PAPER", which is what this said. These rows record no mode at all, and
                // labelling an unknown account as paper money is a guess that happens to sound
                // harmless.
                m.put("tradingMode", "UNKNOWN");
                m.put("tradeType", num(r[9]) > 0 ? "SELL" : "BUY");
                m.put("quantity", (int) num(r[7]));
                m.put("buyPrice", num(r[6]));
                m.put("sellPrice", num(r[9]));
                m.put("charges", num(r[11]));
                m.put("grossPnl", num(r[12]));
                m.put("netPnl", num(r[13]));
                m.put("returnPct", num(r[14]));
                m.put("outcome", str(r[15]));
                m.put("tradeStatus", num(r[9]) > 0 ? "CLOSED" : "OPEN");
                m.put("entryDate", str(r[5]));
                m.put("exitDate", str(r[8]));
                m.put("createdAt", str(r[18]).isBlank() ? str(r[5]) : str(r[18]));
                m.put("isManual", true);
                m.put("systemRemarks", str(r[16]));
                m.put("userRemarks", str(r[17]));
                // Marked, so a reader can see why these rows have no strategy, mode or lifecycle
                // timestamps rather than wondering whether the data is broken.
                m.put("legacy", true);
                m.put("source", "trade_journal");
                // Deliberately unclassified. These rows predate the classification and record
                // neither who placed the trade nor which account it used; calling them
                // "Manual / Paper" would put invented provenance on a financial record.
                classify(m, "UNKNOWN", "UNKNOWN");
                out.add(m);
            }
        } catch (Exception e) {
            log.debug("[TradeJournal] Legacy read skipped: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Attaches a live price and an unrealised P&amp;L to every row that has not been closed.
     *
     * <p>The stored {@code gross_pnl} and {@code net_profit_loss} are written at exit, so for an
     * open position they are legitimately zero - the figure a reader wants there is not stored
     * anywhere and has to be computed at read time against the current price.
     *
     * <p>Realised and unrealised stay in separate fields. Writing the mark into {@code netPnl}
     * would make an open position indistinguishable from a closed one in every total on the page,
     * and a paper gain would be counted as money taken.
     */
    private void markOpenRowsToMarket(List<Map<String, Object>> rows) {
        List<Map<String, Object>> open = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("orderRow"))) {
                if (num(r.get("openQty")) > 0) open.add(r);
                continue;
            }
            String ps = str(r.get("positionStatus")).toUpperCase(Locale.ROOT);
            if ("CLOSED".equals(ps) || "EXPIRED".equals(ps)) continue;
            if (num(r.get("sellPrice")) <= 0 && num(r.get("buyPrice")) > 0
                && !"CLOSED".equalsIgnoreCase(String.valueOf(r.get("tradeStatus")))) {
                open.add(r);
            }
        }
        if (open.isEmpty()) return;
        List<String> keys = open.stream().map(this::priceKeyOf).distinct().toList();
        Map<String, JournalMarketService.Mark> prices;
        try {
            prices = market.currentPrices(keys);
        } catch (Exception e) {
            log.debug("[TradeJournal] Live price lookup skipped: {}", e.getMessage());
            return;
        }
        String today = DateUtil.today();
        for (Map<String, Object> r : open) {
            String key = priceKeyOf(r);
            var pp = prices.get(key);
            double price = pp == null ? 0 : pp.price();
            if (price <= 0) continue;

            // The session this price belongs to, carried through to the screen. A figure labelled
            // "current" that is actually four sessions old reads as a live quote and gets acted on.
            r.put("priceAsOf", pp.asOf());
            r.put("priceSource", pp.source());
            r.put("priceStale", pp.asOf() != null && !today.equals(pp.asOf()));
            boolean order = Boolean.TRUE.equals(r.get("orderRow"));
            JournalPnl.Side side = JournalPnl.Side.of(str(r.get("side")));
            // An order row holds its price in the column of its own side, and may be partly closed.
            double buy = num(r.get(order && side == JournalPnl.Side.SHORT ? "sellPrice" : "buyPrice"));
            int qty = (int) num(r.get(order ? "openQty" : "quantity"));
            JournalPnl.CurveTrade ct = new JournalPnl.CurveTrade(0, "", firstNonBlank(str(r.get("segment")), "EQUITY"),
                side, null, null, buy, null, qty, num(r.get(order ? "openCharges" : "charges")), "USER".equals(str(r.get("chargesSource"))),
                key, date(str(r.get("expiryDate"))), str(r.get("productType")));
            double invested = buy * qty;
            double gross = JournalPnl.gross(side, buy, price, qty);
            // The entry charge is already paid; the exit charge is not yet incurred but is
            // unavoidable, so the shared formula subtracts both. The chart uses the same one.
            double exitCharge = ct.chargesTyped() ? 0 : market.exitEstimate(ct, price);
            double netUnreal = JournalPnl.openPnl(ct, price, market::exitEstimate);

            r.put("currentPrice", price);
            r.put("unrealizedGross", gross);
            r.put("estimatedExitCharges", round(exitCharge));
            r.put("unrealizedNet", netUnreal);
            r.put("returnPct", invested > 0 ? round(netUnreal / invested * 100) : 0);
            r.put("marked", true);
        }
    }

    private String priceKeyOf(Map<String, Object> r) {
        String k = str(r.get("priceKey"));
        return k.isBlank() ? str(r.get("symbol")).toUpperCase(Locale.ROOT) : k;
    }

    private Map<String, Object> map(Object[] r, String source) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r[0]);
        m.put("tradeRef", str(r[1]));
        m.put("symbol", str(r[2]));
        m.put("sector", str(r[3]));
        m.put("strategyKey", str(r[4]));
        m.put("strategyName", str(r[5]));
        m.put("tradingMode", str(r[6]).isBlank() ? "PAPER" : str(r[6]));
        m.put("tradeType", str(r[7]));
        m.put("quantity", (int) num(r[8]));
        m.put("buyPrice", num(r[9]));
        m.put("sellPrice", num(r[10]));
        m.put("stopLoss", num(r[11]));
        m.put("trailingStopLoss", num(r[12]));
        m.put("targetPrice", num(r[13]));
        m.put("capitalUtilized", num(r[14]));
        m.put("charges", num(r[15]));
        m.put("grossPnl", num(r[16]));
        m.put("netPnl", num(r[17]));
        m.put("exitReason", str(r[18]));
        m.put("outcome", str(r[19]));
        m.put("tradeStatus", str(r[20]));
        m.put("filledQty", (int) num(r[21]));
        m.put("pendingQty", (int) num(r[22]));
        m.put("brokerOrderId", str(r[23]));
        m.put("signalAt", str(r[24]));
        m.put("orderPlacedAt", str(r[25]));
        m.put("executedAt", str(r[26]));
        m.put("createdAt", str(r[27]));
        boolean manual = num(r[28]) == 1;
        m.put("isManual", manual);
        classify(m, originOf(manual, str(r[4])), accountOf(str(r[6])));
        m.put("systemRemarks", str(r[29]));
        m.put("userRemarks", str(r[30]));
        m.put("chargesBreakdown", str(r[31]));
        m.put("productType", str(r[32]));
        if (r.length > 33) {
            m.put("segment", str(r[33]));
            m.put("instrumentType", str(r[34]));
            m.put("side", str(r[35]).toUpperCase(Locale.ROOT));
            m.put("expiryDate", str(r[36]).isBlank() ? null : str(r[36]));
            m.put("strike", r[37] == null ? null : num(r[37]));
            m.put("lotSize", (int) num(r[38]));
            m.put("lots", (int) num(r[39]));
            m.put("instrument", str(r[40]));
            String ps = str(r[41]);
            if (ps.isBlank()) ps = num(r[10]) > 0 || "CLOSED".equalsIgnoreCase(str(r[20])) ? "CLOSED" : "OPEN";
            m.put("positionStatus", ps);
            m.put("chargesSource", "USER".equals(str(r[42])) ? "USER" : "CALCULATED");
            m.put("strategyTag", str(r[43]));
            m.put("notes", str(r[30]));
            String entered = firstNonBlank(str(r[24]), str(r[27]));
            m.put("entryDate", entered.length() >= 10 ? entered.substring(0, 10) : null);
            String exited = str(r[26]);
            m.put("exitDate", !"OPEN".equals(ps) && exited.length() >= 10 ? exited.substring(0, 10) : null);
            m.put("priceKey", JournalMarketService.priceKey(str(r[33]), str(r[2]), str(r[34]), str(r[36]),
                r[37] == null ? null : num(r[37])));
        } else {
            m.put("segment", "EQUITY");
            m.put("instrument", str(r[2]));
            m.put("side", "LONG");
            m.put("lotSize", 1);
            m.put("lots", (int) num(r[8]));
        }
        double invested = num(r[9]) * num(r[8]);
        m.put("returnPct", invested > 0 ? round(num(r[17]) / invested * 100) : 0);
        m.put("legacy", false);
        m.put("source", source);
        return m;
    }

    /**
     * Headline figures over the rows being shown, so they always agree with the table above them.
     *
     * <p>Computed from the filtered set rather than queried separately: a summary that answers a
     * different question from the list under it is worse than no summary.
     */
    private Map<String, Object> analytics(List<Map<String, Object>> rows) {
        int wins = 0, losses = 0, closed = 0, open = 0, partial = 0, rejected = 0;
        double gross = 0, net = 0, chargeTotal = 0, sumWin = 0, sumLoss = 0;
        // Unrealised is totalled separately and never folded into net: a paper gain on an open
        // position is not money taken, and a single "Net P&L" mixing the two would overstate what
        // the account actually holds.
        double unrealized = 0;
        int markedCount = 0;
        int mirrored = 0;
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("mirrored"))) { mirrored++; continue; }   // its position is listed already
            String st = String.valueOf(r.get("tradeStatus")).toUpperCase(Locale.ROOT);
            if ("PARTIAL".equals(st)) partial++;
            if (Boolean.TRUE.equals(r.get("orderRow"))) {
                if (!Boolean.TRUE.equals(r.get("filled"))) {
                    if (List.of("REJECTED", "CANCELLED", "EXPIRED").contains(st)) rejected++;
                    continue;
                }
                double n = num(r.get("netPnl"));
                gross += num(r.get("grossPnl"));
                net += n;
                chargeTotal += num(r.get("charges"));
                if (Boolean.TRUE.equals(r.get("closesPosition"))) {
                    closed++;
                    if (n > 0) { wins++; sumWin += n; } else if (n < 0) { losses++; sumLoss += Math.abs(n); }
                }
                if (num(r.get("openQty")) > 0) {
                    open++;
                    if (Boolean.TRUE.equals(r.get("marked"))) { unrealized += num(r.get("unrealizedNet")); markedCount++; }
                }
                continue;
            }
            String ps = str(r.get("positionStatus")).toUpperCase(Locale.ROOT);
            boolean settled = "CLOSED".equals(ps) || "EXPIRED".equals(ps);
            if (!settled && ("REJECTED".equals(st) || "CANCELLED".equals(st) || "EXPIRED".equals(st))) { rejected++; continue; }
            double n = num(r.get("netPnl"));
            gross += num(r.get("grossPnl"));
            net += n;
            chargeTotal += num(r.get("charges"));
            boolean isClosed = num(r.get("sellPrice")) > 0 || "CLOSED".equals(st) || "FILLED".equals(st);
            // An expired option settles at 0, so "has an exit price" is not the test for it.
            if (settled || (isClosed && num(r.get("sellPrice")) > 0)) {
                closed++;
                if (n > 0) { wins++; sumWin += n; } else if (n < 0) { losses++; sumLoss += Math.abs(n); }
            } else {
                open++;
                if (Boolean.TRUE.equals(r.get("marked"))) {
                    unrealized += num(r.get("unrealizedNet"));
                    markedCount++;
                }
            }
        }
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("totalTrades", rows.size() - mirrored);
        a.put("closedTrades", closed);
        a.put("openTrades", open);
        a.put("partialTrades", partial);
        a.put("rejectedTrades", rejected);
        a.put("winningTrades", wins);
        a.put("losingTrades", losses);
        a.put("winRate", closed > 0 ? round((double) wins / closed * 100) : 0);
        a.put("grossPnl", round(gross));
        a.put("totalCharges", round(chargeTotal));
        a.put("netPnl", round(net));
        a.put("unrealizedPnl", round(unrealized));
        a.put("markedPositions", markedCount);
        // Stated, because "0 of 4 priced" and "4 positions flat" look identical on screen and
        // mean opposite things - the first is a dead price feed.
        a.put("unpricedOpenPositions", open - markedCount);
        a.put("totalPnl", round(net + unrealized));
        a.put("averageProfit", wins > 0 ? round(sumWin / wins) : 0);
        a.put("averageLoss", losses > 0 ? round(sumLoss / losses) : 0);
        a.put("profitFactor", sumLoss > 0 ? round(sumWin / sumLoss) : null);
        return a;
    }

    /** The headline figures again, one block per account, so the two are never summed together. */
    private Map<String, Object> analyticsByAccount(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> byAccount = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            byAccount.computeIfAbsent(str(r.get("accountType")), k -> new ArrayList<>()).add(r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (var e : byAccount.entrySet()) out.put(e.getKey(), analytics(e.getValue()));
        return out;
    }

    /**
     * The classification matrix the specification asks for: origin against account.
     *
     * <p>Counted here rather than in the screen, so the table, the API and the CSV cannot report
     * three different breakdowns of the same rows. Only non-empty cells are returned - a grid of
     * zeros tells a reader nothing about what they actually have.
     */
    private Map<String, Object> classificationMatrix(List<Map<String, Object>> rows) {
        Map<String, Map<String, Integer>> grid = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            grid.computeIfAbsent(str(r.get("tradeOrigin")), k -> new LinkedHashMap<>())
                .merge(str(r.get("accountType")), 1, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (var e : grid.entrySet()) {
            Map<String, Object> cell = new LinkedHashMap<>();
            cell.put("label", originLabel(e.getKey()));
            int total = 0;
            for (var a : e.getValue().entrySet()) {
                cell.put(a.getKey(), a.getValue());
                total += a.getValue();
            }
            cell.put("total", total);
            out.put(e.getKey(), cell);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<String> distinct(String column, Long userId) {
        try {
            List<Object> vals = em.createNativeQuery(
                "SELECT DISTINCT " + column + " FROM trading_journal WHERE user_id=? AND "
              + column + " IS NOT NULL AND " + column + " <> '' ORDER BY 1")
                .setParameter(1, userId).getResultList();
            List<String> out = new ArrayList<>();
            for (Object v : vals) out.add(str(v));
            return out;
        } catch (Exception e) { return List.of(); }
    }

    // ==================================================================== write

    /**
     * A manual trade as typed on the form, checked. Built by {@link #validate}, which is pure so
     * the rules can be tested without a database.
     *
     * <p>buy_price keeps the ENTRY price and sell_price the EXIT price whichever the side, as every
     * manual row always has; {@code side} says which way the position was.
     */
    public record ManualTrade(String tradingMode, String segment, String instrumentType,
                              JournalPnl.Side side, String symbol, LocalDate entryDate,
                              double entryPrice, LocalDate exitDate, Double exitPrice, int lots,
                              int lotSize, int quantity, LocalDate expiry, Double strike,
                              Double typedCharges, String strategyTag, String notes, String sector,
                              String product, double stopLoss, double target, double trailing,
                              String exitReason) {
        public boolean closed() { return exitPrice != null; }
        public String label() { return JournalPnl.label(symbol, instrumentType, expiry, strike); }
        public String priceKey() {
            return JournalMarketService.priceKey(segment, symbol, instrumentType,
                expiry == null ? null : expiry.toString(), strike);
        }
    }

    /**
     * The form's rules, with an error per field so the screen can show each one beside its box.
     *
     * <ul>
     *   <li>Equity: a whole, positive quantity. Futures and options: whole, positive lots and lot
     *       size; quantity = lots x lot size.</li>
     *   <li>Futures and options need an expiry, not before the entry date; options also need
     *       CE/PE and a strike.</li>
     *   <li>The exit date is not before the entry date (nor after expiry); an exit date needs an
     *       exit price.</li>
     * </ul>
     *
     * @param requireNotes false for the live preview, which runs while the form is half filled
     */
    public static Map<String, String> validate(Map<String, Object> req, LocalDate today,
                                               boolean requireNotes, ManualTrade[] result) {
        Map<String, String> err = new LinkedHashMap<>();
        String typeIn = str(req.get("tradeType")).toUpperCase(Locale.ROOT);
        String modeIn = str(req.get("tradingMode")).toUpperCase(Locale.ROOT);
        // "Manual" on the new form is a real-money trade; the older form sends REAL / PAPER.
        String mode = "MANUAL".equals(typeIn) || "REAL".equals(typeIn) ? "REAL"
                    : "PAPER".equals(typeIn) ? "PAPER"
                    : ("REAL".equals(modeIn) || "LIVE".equals(modeIn)) ? "REAL" : "PAPER";
        String segment = str(req.get("segment")).toUpperCase(Locale.ROOT);
        if (segment.isBlank() || "EQ".equals(segment)) segment = "EQUITY";
        if ("FUT".equals(segment) || "FUTURE".equals(segment)) segment = "FUTURES";
        if ("OPT".equals(segment) || "OPTION".equals(segment)) segment = "OPTIONS";
        if (!List.of("EQUITY", "FUTURES", "OPTIONS").contains(segment)) {
            err.put("segment", "Segment must be Equity, Futures or Options.");
            segment = "EQUITY";
        }
        boolean fno = !"EQUITY".equals(segment);
        JournalPnl.Side side = JournalPnl.Side.of(firstNonBlank(str(req.get("side")), "LONG")
            .replace("BUY", "LONG").replace("SELL", "SHORT"));

        String symbol = str(req.get("symbol")).toUpperCase(Locale.ROOT);
        if (symbol.isBlank()) err.put("symbol", fno ? "Choose the underlying." : "Symbol is required.");

        LocalDate entryDate = date(firstNonBlank(str(req.get("entryDate")), today.toString()));
        if (entryDate == null) err.put("entryDate", "Entry date must be a date (YYYY-MM-DD).");
        else if (entryDate.isAfter(today)) err.put("entryDate", "Entry date cannot be in the future.");

        double entryPrice = num(firstNonNull(req.get("entryPrice"), req.get("buyPrice")));
        if (!(entryPrice > 0)) err.put("entryPrice", fno && "OPTIONS".equals(segment)
            ? "Entry premium must be above zero." : "Entry price must be above zero.");

        String instrumentType = "EQ";
        int lots, lotSize, qty;
        LocalDate expiry = null;
        Double strike = null;
        if (!fno) {
            Integer q = wholeNumber(req.get("quantity"));
            if (q == null || q <= 0) err.put("quantity", "Quantity must be a positive whole number.");
            qty = q == null ? 0 : Math.max(0, q);
            lots = qty;
            lotSize = 1;
        } else {
            Integer l = wholeNumber(req.get("lots"));
            if (l == null || l <= 0) err.put("lots", "Lots must be a positive whole number.");
            Integer ls = wholeNumber(req.get("lotSize"));
            if (ls == null || ls <= 0) err.put("lotSize", "Lot size must be a positive whole number.");
            lots = l == null ? 0 : Math.max(0, l);
            lotSize = ls == null ? 0 : Math.max(0, ls);
            qty = lots * lotSize;
            expiry = date(str(req.get("expiry")).isBlank() ? str(req.get("expiryDate")) : str(req.get("expiry")));
            if (expiry == null) err.put("expiry", "Expiry is required.");
            else if (entryDate != null && expiry.isBefore(entryDate))
                err.put("expiry", "Expiry cannot be before the entry date.");
            if ("FUTURES".equals(segment)) {
                instrumentType = "FUT";
            } else {
                String ot = firstNonBlank(str(req.get("optionType")), str(req.get("instrumentType"))).toUpperCase(Locale.ROOT);
                if (ot.startsWith("C")) ot = "CE";
                else if (ot.startsWith("P")) ot = "PE";
                if (!"CE".equals(ot) && !"PE".equals(ot)) err.put("optionType", "Choose CE or PE.");
                instrumentType = "CE".equals(ot) || "PE".equals(ot) ? ot : "CE";
                double k = num(req.get("strike"));
                if (!(k > 0)) err.put("strike", "Strike is required for an option.");
                strike = k > 0 ? Math.round(k * 100.0) / 100.0 : null;
            }
        }

        Object exitRaw = firstNonNull(req.get("exitPrice"), req.get("sellPrice"));
        Double exitPrice = str(exitRaw).isBlank() || num(exitRaw) == 0 ? null : num(exitRaw);
        String exitDateIn = str(req.get("exitDate"));
        LocalDate exitDate = null;
        if (exitPrice != null && exitPrice < 0) { err.put("exitPrice", "Exit price cannot be negative."); exitPrice = null; }
        if (!exitDateIn.isBlank()) {
            exitDate = date(exitDateIn);
            if (exitDate == null) err.put("exitDate", "Exit date must be a date (YYYY-MM-DD).");
            else if (exitPrice == null) err.put("exitPrice", "Enter the exit price, or clear the exit date.");
        }
        if (exitPrice != null && exitDate == null && exitDateIn.isBlank()) exitDate = today;
        if (exitDate != null && entryDate != null && exitDate.isBefore(entryDate))
            err.put("exitDate", "Exit date cannot be before the entry date.");
        else if (exitDate != null && exitDate.isAfter(today))
            err.put("exitDate", "Exit date cannot be in the future.");
        else if (exitDate != null && expiry != null && exitDate.isAfter(expiry))
            err.put("exitDate", "Exit date cannot be after expiry - an expired contract settles on its own.");

        Double typed = null;
        if (!str(req.get("charges")).isBlank()) {
            typed = num(req.get("charges"));
            if (typed < 0) err.put("charges", "Charges cannot be negative.");
        }
        String notes = firstNonBlank(str(req.get("notes")), str(req.get("entryRemark")));
        if (requireNotes && notes.isBlank()) err.put("notes", "Notes are required - why was this trade taken?");
        double sl = num(req.get("stopLoss")), tg = num(req.get("targetPrice")), tsl = num(req.get("trailingStopLoss"));
        if (sl < 0 || tg < 0 || tsl < 0) err.put("stopLoss", "Stop loss, target and trailing stop cannot be negative.");

        String product = str(req.get("productType")).toUpperCase(Locale.ROOT);
        if (product.isBlank()) product = fno ? "NRML" : "DELIVERY";
        if (result != null && result.length > 0) {
            result[0] = new ManualTrade(mode, segment, instrumentType, side, symbol, entryDate,
                entryPrice, exitDate, exitPrice, lots, lotSize, qty, expiry, strike, typed,
                str(req.get("strategyTag")), notes, str(req.get("sector")), product, sl, tg, tsl,
                str(req.get("exitReason")));
        }
        return err;
    }

    /** Charges, gross and net of a trade, all from the shared formula. */
    public record Figures(BrokerageCalculator.Charges entryLeg, BrokerageCalculator.Charges exitLeg,
                          double charges, double gross, double net) {}

    Figures figures(ManualTrade t) {
        BrokerageCalculator.Charges in = market.leg(t.segment(), t.product(), true, t.side(), t.entryPrice(), t.quantity());
        BrokerageCalculator.Charges out = t.closed()
            ? market.leg(t.segment(), t.product(), false, t.side(), t.exitPrice(), t.quantity()) : null;
        double c = t.typedCharges() != null ? t.typedCharges()
            : round(in.total() + (out == null ? 0 : out.total()));
        double gross = t.closed() ? JournalPnl.gross(t.side(), t.entryPrice(), t.exitPrice(), t.quantity()) : 0;
        double net = t.closed() ? JournalPnl.pnl(t.side(), t.entryPrice(), t.exitPrice(), t.quantity(), c) : 0;
        return new Figures(in, out, c, gross, net);
    }

    /**
     * The live preview under the form: quantity, money in, and P&amp;L when an exit is given -
     * from the same function that stores the trade, so the preview is what gets saved.
     */
    public Map<String, Object> preview(Map<String, Object> req) {
        Map<String, Object> out = new LinkedHashMap<>();
        ManualTrade[] t = new ManualTrade[1];
        Map<String, String> err = validate(req, DateUtil.todayDate(), false, t);
        ManualTrade m = t[0];
        out.put("errors", err);
        out.put("quantity", m.quantity());
        out.put("instrument", m.symbol().isBlank() ? "" : m.label());
        double value = round(m.entryPrice() * m.quantity());
        // Money committed: the premium paid on a bought option, the full value of shares. A future
        // or a sold option is margined, and the margin is set by the broker's risk system - so
        // the contract value is shown and called that, rather than a margin figure made up here.
        boolean margined = "FUTURES".equals(m.segment()) || ("OPTIONS".equals(m.segment()) && m.side() == JournalPnl.Side.SHORT);
        out.put("investedLabel", margined ? "Contract value (margin set by broker)"
            : "OPTIONS".equals(m.segment()) ? "Premium paid" : "Invested");
        out.put("invested", value);
        if (m.entryPrice() > 0 && m.quantity() > 0) {
            Figures f = figures(m);
            out.put("charges", f.charges());
            out.put("chargesSource", m.typedCharges() != null ? "USER" : "CALCULATED");
            out.put("entryCharges", f.entryLeg().asMap());
            if (f.exitLeg() != null) out.put("exitCharges", f.exitLeg().asMap());
            if (m.closed()) {
                out.put("grossPnl", f.gross());
                out.put("netPnl", f.net());
                out.put("returnPct", value > 0 ? round(f.net() / value * 100) : null);
            }
        }
        return out;
    }

    /**
     * Record a trade by hand, with charges computed rather than typed (unless typed on the form).
     *
     * <p>Writes to {@code trading_journal} with {@code is_manual = 1}, so a manual entry sits in
     * the same journal as everything else and is still identifiable. No broker order is placed:
     * recording that you bought something is not an instruction to buy it.
     */
    public Map<String, Object> saveManual(Long userId, Long institutionId, String userName,
                                          Map<String, Object> req) {
        return saveRecord(userId, institutionId, userName, null, req, true);
    }

    /** As {@link #saveManual}; {@code rebuildCurve=false} lets a bulk upload rebuild once at the end. */
    public Map<String, Object> saveManual(Long userId, Long institutionId, String userName,
                                          Map<String, Object> req, boolean rebuildCurve) {
        return saveRecord(userId, institutionId, userName, null, req, rebuildCurve);
    }

    /**
     * Create ({@code id == null}) or correct a manual trade - open or closed, any segment.
     * Only the user's own hand-entered rows can be corrected: a system trade is what the broker
     * filled, and a broker-imported leg is the broker's record.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> saveRecord(Long userId, Long institutionId, String userName, Long id,
                                          Map<String, Object> req, boolean rebuildCurve) {
        Map<String, Object> out = new LinkedHashMap<>();
        ManualTrade[] holder = new ManualTrade[1];
        Map<String, String> err = validate(req, DateUtil.todayDate(), true, holder);
        if (!err.isEmpty()) {
            out.put("success", false);
            out.put("errors", err);
            out.put("message", String.join(" ", err.values()));
            return out;
        }
        ManualTrade t = holder[0];
        LocalDate oldEntry = null;
        if (id != null) {
            List<Object> prior = em.createNativeQuery(
                "SELECT SUBSTRING(COALESCE(NULLIF(signal_at,''),created_at),1,10) FROM trading_journal "
              + "WHERE id=?1 AND user_id=?2 AND COALESCE(is_manual,0)=1 AND LOWER(COALESCE(strategy_key,''))='manual'")
                .setParameter(1, id).setParameter(2, userId).getResultList();
            if (prior.isEmpty()) {
                out.put("success", false);
                out.put("message", "No manual trade of yours with that id. System trades and "
                    + "broker-imported trades cannot be edited here.");
                return out;
            }
            oldEntry = date(str(prior.get(0)));
        }
        Figures f = figures(t);
        Map<String, Object> breakdown = t.typedCharges() != null
            ? Map.of("source", "USER", "total", t.typedCharges())
            : (f.exitLeg() == null ? f.entryLeg() : f.entryLeg().plus(f.exitLeg())).asMap();
        boolean closed = t.closed();
        boolean longSide = t.side() == JournalPnl.Side.LONG;
        String now = DateUtil.now();
        String entryAt = t.entryDate() + " 00:00:00";
        String exitAt = closed ? t.exitDate() + " 00:00:00" : null;
        String label = t.label();
        String sector = t.sector().isBlank() ? ("EQUITY".equals(t.segment()) ? "Miscellaneous" : "F&O") : t.sector();
        String outcome = closed ? (f.net() > 0 ? "Win" : f.net() < 0 ? "Loss" : "Scratch") : "Open Trade";
        String remarks = "Manual entry. " + (t.typedCharges() != null ? "Charges as typed."
            : "Charges computed at Dhan's published rates.");
        String tradeType = closed ? (longSide ? "SELL" : "BUY") : (longSide ? "BUY" : "SELL");

        try {
            if (id == null) {
                String ref = "TJM-" + userId + "-" + DateUtil.today().replace("-", "") + "-"
                    + Math.abs((label + t.entryPrice() + t.quantity() + System.nanoTime()).hashCode() % 100000);
                tx.executeWithoutResult(s -> em.createNativeQuery(
                    "INSERT INTO trading_journal(trade_ref,user_id,institution_id,user_name,strategy_key,"
                  + "strategy_name,trading_mode,trade_type,stock_name,symbol,sector,quantity,buy_price,"
                  + "sell_price,stop_loss,trailing_stop_loss,target_price,capital_utilized,"
                  + "brokerage_charges,gross_pnl,net_profit_loss,exit_reason,outcome,system_remarks,"
                  + "user_remarks,created_at,updated_at,charges_breakdown,trade_status,filled_qty,"
                  + "pending_qty,is_manual,product_type,signal_at,order_placed_at,executed_at,"
                  + "segment,instrument_type,position_side,expiry_date,strike,lot_size,lots,strategy_tag,"
                  + "position_status,charges_source,instrument_label) "
                  + "VALUES(?1,?2,?3,?4,'manual','Manual Trade',?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,"
                  + "?17,?18,?19,?20,?21,?22,?23,?24,?24,?25,?26,?10,0,1,?27,?28,?28,CAST(?29 AS TEXT),"
                  + "?30,?31,?32,CAST(?33 AS TEXT),CAST(?34 AS DOUBLE PRECISION),?35,?36,?37,?38,?39,?40)")
                    .setParameter(1, ref).setParameter(2, userId).setParameter(3, institutionId)
                    .setParameter(4, userName == null ? "" : userName)
                    .setParameter(5, t.tradingMode()).setParameter(6, tradeType)
                    .setParameter(7, label).setParameter(8, t.symbol()).setParameter(9, sector)
                    .setParameter(10, t.quantity()).setParameter(11, t.entryPrice())
                    .setParameter(12, closed ? t.exitPrice() : 0.0)
                    .setParameter(13, t.stopLoss()).setParameter(14, t.trailing()).setParameter(15, t.target())
                    .setParameter(16, round(t.entryPrice() * t.quantity()))
                    .setParameter(17, f.charges()).setParameter(18, f.gross()).setParameter(19, f.net())
                    .setParameter(20, closed ? firstNonBlank(t.exitReason(), "Manual Exit") : "")
                    .setParameter(21, outcome).setParameter(22, remarks).setParameter(23, t.notes())
                    .setParameter(24, now).setParameter(25, toJson(breakdown))
                    .setParameter(26, closed ? "CLOSED" : "OPEN")
                    .setParameter(27, t.product()).setParameter(28, entryAt)
                    .setParameter(29, exitAt == null ? null : exitAt)
                    .setParameter(30, t.segment()).setParameter(31, t.instrumentType())
                    .setParameter(32, t.side().name())
                    .setParameter(33, t.expiry() == null ? null : t.expiry().toString())
                    .setParameter(34, t.strike() == null ? null : String.valueOf(t.strike()))
                    .setParameter(35, t.lotSize()).setParameter(36, t.lots())
                    .setParameter(37, t.strategyTag()).setParameter(38, closed ? "CLOSED" : "OPEN")
                    .setParameter(39, t.typedCharges() != null ? "USER" : "CALCULATED")
                    .setParameter(40, label)
                    .executeUpdate());
                out.put("tradeRef", ref);
            } else {
                final int[] n = {0};
                tx.executeWithoutResult(s -> n[0] = em.createNativeQuery(
                    "UPDATE trading_journal SET trading_mode=?1, trade_type=?2, stock_name=?3, symbol=?4, "
                  + "sector=?5, quantity=?6, filled_qty=?6, buy_price=?7, sell_price=?8, stop_loss=?9, "
                  + "trailing_stop_loss=?10, target_price=?11, capital_utilized=?12, brokerage_charges=?13, "
                  + "gross_pnl=?14, net_profit_loss=?15, exit_reason=?16, outcome=?17, user_remarks=?18, "
                  + "updated_at=?19, charges_breakdown=?20, trade_status=?21, product_type=?22, "
                  + "signal_at=?23, order_placed_at=?23, executed_at=CAST(?24 AS TEXT), segment=?25, "
                  + "instrument_type=?26, position_side=?27, expiry_date=CAST(?28 AS TEXT), "
                  + "strike=CAST(?29 AS DOUBLE PRECISION), lot_size=?30, lots=?31, strategy_tag=?32, "
                  + "position_status=?33, charges_source=?34, instrument_label=?35, system_remarks=?36 "
                  + "WHERE id=?37 AND user_id=?38 AND COALESCE(is_manual,0)=1 AND LOWER(COALESCE(strategy_key,''))='manual'")
                    .setParameter(1, t.tradingMode()).setParameter(2, tradeType).setParameter(3, label)
                    .setParameter(4, t.symbol()).setParameter(5, sector).setParameter(6, t.quantity())
                    .setParameter(7, t.entryPrice()).setParameter(8, closed ? t.exitPrice() : 0.0)
                    .setParameter(9, t.stopLoss()).setParameter(10, t.trailing()).setParameter(11, t.target())
                    .setParameter(12, round(t.entryPrice() * t.quantity()))
                    .setParameter(13, f.charges()).setParameter(14, f.gross()).setParameter(15, f.net())
                    .setParameter(16, closed ? firstNonBlank(t.exitReason(), "Manual Exit") : "")
                    .setParameter(17, outcome).setParameter(18, t.notes()).setParameter(19, now)
                    .setParameter(20, toJson(breakdown)).setParameter(21, closed ? "CLOSED" : "OPEN")
                    .setParameter(22, t.product()).setParameter(23, entryAt)
                    .setParameter(24, exitAt == null ? null : exitAt)
                    .setParameter(25, t.segment()).setParameter(26, t.instrumentType())
                    .setParameter(27, t.side().name())
                    .setParameter(28, t.expiry() == null ? null : t.expiry().toString())
                    .setParameter(29, t.strike() == null ? null : String.valueOf(t.strike()))
                    .setParameter(30, t.lotSize()).setParameter(31, t.lots())
                    .setParameter(32, t.strategyTag()).setParameter(33, closed ? "CLOSED" : "OPEN")
                    .setParameter(34, t.typedCharges() != null ? "USER" : "CALCULATED")
                    .setParameter(35, label).setParameter(36, remarks)
                    .setParameter(37, id).setParameter(38, userId)
                    .executeUpdate());
                if (n[0] == 0) {
                    out.put("success", false);
                    out.put("message", "Nothing was updated.");
                    return out;
                }
            }
        } catch (Exception e) {
            log.warn("[TradeJournal] Manual save failed: {}", e.getMessage());
            out.put("success", false);
            out.put("message", "Could not record the trade: " + e.getMessage());
            return out;
        }

        LocalDate from = oldEntry == null || t.entryDate().isBefore(oldEntry) ? t.entryDate() : oldEntry;
        if (rebuildCurve) curveChanged(userId, from);
        out.put("success", true);
        out.put("charges", breakdown);
        out.put("grossPnl", f.gross());
        out.put("netPnl", f.net());
        out.put("quantity", t.quantity());
        out.put("instrument", label);
        out.put("message", (id == null ? "Recorded " : "Updated ") + label + ": " + t.quantity()
            + " at " + t.entryPrice() + ". Charges " + f.charges()
            + (t.typedCharges() != null ? " (as typed)" : " (Dhan's rates)")
            + (closed ? ", net P&L " + f.net() : ", position left open") + ". No broker order was placed.");
        return out;
    }

    /** Tell the equity curve a trade changed. Never fails the save that triggered it. */
    void curveChanged(Long userId, LocalDate from) {
        try {
            EquityCurveService c = curve.getIfAvailable();
            if (c != null && userId != null) c.onTradeChanged(userId, from);
        } catch (Exception e) {
            log.warn("[TradeJournal] Equity curve not refreshed: {}", e.getMessage());
        }
    }

    /**
     * Close an open manual position at an exit price, computing the exit charges and net P&amp;L
     * with the shared formula (long or short, any segment).
     *
     * <p>Only ever touches a manual row. A system-generated trade is closed by the thing that owns
     * it - the position monitor or the broker.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> closeManual(Long userId, long id, double exitPrice,
                                           String exitDate, String closingRemark) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (exitPrice <= 0) {
            out.put("success", false);
            out.put("message", "An exit price above zero is required.");
            return out;
        }
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT quantity, buy_price, COALESCE(product_type,'DELIVERY'), COALESCE(instrument_label,symbol), "
              + "UPPER(COALESCE(segment,'EQUITY')), COALESCE(position_side,'LONG'), COALESCE(brokerage_charges,0), "
              + "UPPER(COALESCE(charges_source,'')), SUBSTRING(COALESCE(NULLIF(signal_at,''),created_at),1,10), expiry_date "
              + "FROM trading_journal WHERE id=?1 AND user_id=?2 AND COALESCE(is_manual,0)=1 "
              + "AND COALESCE(trade_status,'')<>'CLOSED' AND UPPER(COALESCE(position_status,'OPEN'))='OPEN'")
                .setParameter(1, id).setParameter(2, userId).getResultList();
            if (rows.isEmpty()) {
                out.put("success", false);
                out.put("message", "No open manual trade with that id. A system trade cannot be "
                    + "closed from here - it is closed by whatever opened it.");
                return out;
            }
            Object[] r = rows.get(0);
            int qty = (int) num(r[0]);
            double entry = num(r[1]);
            String segment = str(r[4]);
            JournalPnl.Side side = JournalPnl.Side.of(str(r[5]));
            boolean typed = "USER".equals(str(r[7]));
            LocalDate entryDay = date(str(r[8]));
            LocalDate when = notBlank(exitDate) ? date(exitDate) : DateUtil.todayDate();
            if (when == null) { out.put("success", false); out.put("message", "Exit date must be a date (YYYY-MM-DD)."); return out; }
            if (entryDay != null && when.isBefore(entryDay)) {
                out.put("success", false);
                out.put("message", "Exit date cannot be before the entry date (" + entryDay + ").");
                return out;
            }
            LocalDate expiry = date(str(r[9]));
            if (expiry != null && when.isAfter(expiry)) {
                out.put("success", false);
                out.put("message", "Exit date cannot be after expiry (" + expiry + ").");
                return out;
            }
            var exitLeg = market.leg(segment, str(r[2]), false, side, exitPrice, qty);
            double totalCharges = typed ? num(r[6]) : round(num(r[6]) + exitLeg.total());
            double gross = JournalPnl.gross(side, entry, exitPrice, qty);
            double net = JournalPnl.pnl(side, entry, exitPrice, qty, totalCharges);

            tx.executeWithoutResult(s -> em.createNativeQuery(
                "UPDATE trading_journal SET sell_price=?, trade_type=?, trade_status='CLOSED', position_status='CLOSED', "
              + "gross_pnl=?, brokerage_charges=?, net_profit_loss=?, "
              + "outcome=?, exit_reason=?, executed_at=?, user_remarks=CASE WHEN ?='' THEN user_remarks "
              + "ELSE ? END, updated_at=? WHERE id=?")
                .setParameter(1, exitPrice)
                .setParameter(2, side == JournalPnl.Side.LONG ? "SELL" : "BUY")
                .setParameter(3, gross).setParameter(4, totalCharges).setParameter(5, net)
                .setParameter(6, net > 0 ? "Win" : net < 0 ? "Loss" : "Scratch")
                .setParameter(7, "Manual Exit")
                .setParameter(8, when + " 00:00:00")
                .setParameter(9, closingRemark == null ? "" : closingRemark)
                .setParameter(10, closingRemark == null ? "" : closingRemark)
                .setParameter(11, DateUtil.now())
                .setParameter(12, id)
                .executeUpdate());
            curveChanged(userId, entryDay == null ? when : entryDay);

            out.put("success", true);
            out.put("grossPnl", gross);
            out.put("charges", totalCharges);
            out.put("exitCharges", exitLeg.asMap());
            out.put("netPnl", net);
            out.put("message", "Closed " + str(r[3]) + " at " + exitPrice + ". Gross " + gross
                + ", charges " + totalCharges + ", net " + net + ".");
        } catch (Exception e) {
            log.warn("[TradeJournal] Manual close failed: {}", e.getMessage());
            out.put("success", false);
            out.put("message", "Could not close the trade: " + e.getMessage());
        }
        return out;
    }

    /** Correct a manual trade: the full record, as on the form. */
    public Map<String, Object> updateManual(Long userId, long id, Map<String, Object> req) {
        return saveRecord(userId, null, null, id, req, true);
    }

    /**
     * Open manual positions, marked to market with the shared formula, net of the exit charge
     * still to pay (unless the charges were typed as the trade's total).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> openManualPositions(Long userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT id,trade_ref,symbol,sector,quantity,buy_price,stop_loss,target_price,"
              + "brokerage_charges,created_at,COALESCE(product_type,'DELIVERY'),user_remarks,"
              + "trailing_stop_loss,signal_at,trading_mode,UPPER(COALESCE(segment,'EQUITY')),"
              + "UPPER(COALESCE(instrument_type,'EQ')),COALESCE(position_side,'LONG'),expiry_date,strike,"
              + "COALESCE(lot_size,1),COALESCE(lots,quantity),COALESCE(instrument_label,symbol),"
              + "UPPER(COALESCE(charges_source,'')),strategy_tag "
              + "FROM trading_journal WHERE user_id=? AND COALESCE(is_manual,0)=1 "
              + "AND COALESCE(trade_status,'')<>'CLOSED' AND COALESCE(sell_price,0)<=0 "
              + "AND UPPER(COALESCE(position_status,'OPEN'))='OPEN' "
              + "ORDER BY id DESC")
                .setParameter(1, userId).getResultList();
            List<String> keys = new ArrayList<>();
            for (Object[] r : rows) {
                keys.add(JournalMarketService.priceKey(str(r[15]), str(r[2]), str(r[16]), str(r[18]),
                    r[19] == null ? null : num(r[19])));
            }
            Map<String, JournalMarketService.Mark> prices = keys.isEmpty() ? Map.of() : market.currentPrices(keys);

            double totalInvested = 0, totalUnrealized = 0;
            String today = DateUtil.today();
            for (int i = 0; i < rows.size(); i++) {
                Object[] r = rows.get(i);
                String key = keys.get(i);
                int qty = (int) num(r[4]);
                double buy = num(r[5]);
                JournalPnl.Side side = JournalPnl.Side.of(str(r[17]));
                var pp = prices.get(key);
                double price = pp == null ? 0 : pp.price();
                double invested = round(buy * qty);
                String traded = str(r[13]);
                LocalDate tradeDay = date(traded.length() >= 10 ? traded.substring(0, 10) : str(r[9]));
                JournalPnl.CurveTrade ct = new JournalPnl.CurveTrade(((Number) r[0]).longValue(),
                    EquityCurveService.typeOf(str(r[14]).toUpperCase(Locale.ROOT)), str(r[15]), side, tradeDay,
                    null, buy, null, qty, num(r[8]), "USER".equals(str(r[23])), key, date(str(r[18])), str(r[10]));
                double unreal = price > 0 ? JournalPnl.gross(side, buy, price, qty) : 0;
                double exitCharge = price > 0 && !ct.chargesTyped() ? market.exitEstimate(ct, price) : 0;
                double netUnreal = price > 0 ? JournalPnl.openPnl(ct, price, market::exitEstimate) : 0;

                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r[0]);
                m.put("tradeRef", str(r[1]));
                m.put("symbol", str(r[2]));
                m.put("instrument", str(r[22]));
                m.put("segment", str(r[15]));
                m.put("instrumentType", str(r[16]));
                m.put("side", side.name());
                m.put("expiryDate", str(r[18]).isBlank() ? null : str(r[18]));
                m.put("strike", r[19] == null ? null : num(r[19]));
                m.put("lotSize", (int) num(r[20]));
                m.put("lots", (int) num(r[21]));
                m.put("sector", str(r[3]));
                m.put("quantity", qty);
                m.put("buyPrice", buy);
                m.put("currentPrice", price > 0 ? price : null);
                m.put("stopLoss", num(r[6]));
                m.put("targetPrice", num(r[7]));
                m.put("entryCharges", num(r[8]));
                m.put("chargesSource", "USER".equals(str(r[23])) ? "USER" : "CALCULATED");
                m.put("estimatedExitCharges", price > 0 ? round(exitCharge) : null);
                m.put("invested", invested);
                m.put("unrealizedPnl", price > 0 ? unreal : null);
                m.put("netUnrealizedPnl", price > 0 ? netUnreal : null);
                m.put("unrealizedPct", price > 0 && invested > 0 ? round(unreal / invested * 100) : null);
                m.put("priceAsOf", pp == null ? null : pp.asOf());
                m.put("priceSource", pp == null ? null : pp.source());
                m.put("priceStale", pp != null && pp.asOf() != null && !today.equals(pp.asOf()));
                m.put("entryDate", str(r[9]));
                m.put("entryRemark", str(r[11]));
                m.put("notes", str(r[11]));
                m.put("productType", str(r[10]));
                m.put("trailingStopLoss", num(r[12]));
                m.put("tradeDate", tradeDay == null ? null : tradeDay.toString());
                m.put("tradingMode", str(r[14]));
                m.put("strategyTag", str(r[24]));
                list.add(m);
                totalInvested += invested;
                if (price > 0) totalUnrealized += netUnreal;
            }
            out.put("success", true);
            out.put("positions", list);
            out.put("count", list.size());
            out.put("totalInvested", round(totalInvested));
            out.put("totalNetUnrealized", round(totalUnrealized));
        } catch (Exception e) {
            log.warn("[TradeJournal] Open manual positions failed: {}", e.getMessage());
            out.put("success", false);
            out.put("positions", list);
            out.put("message", e.getMessage());
        }
        return out;
    }

    /** Lot size and expiries of an F&amp;O underlying, from the instrument master. */
    public Map<String, Object> fnoMeta(String underlying) { return market.fnoMeta(underlying); }

    /** Strikes listed for an option expiry. */
    public List<Double> fnoStrikes(String underlying, String expiry) { return market.strikes(underlying, expiry); }

    /**
     * Symbol suggestions for the manual-entry box.
     *
     * <p>Searches the instrument master, not the uploaded list: a trade can legitimately be
     * recorded for a stock that was never uploaded, and restricting the search to the tracked
     * universe would make the journal unable to describe trades the user actually took.
     *
     * <p>A prefix match sorts above a contained match, so typing "TAT" offers TATAMOTORS before
     * SWARAJTAT. Within each group the shorter symbol wins, which puts the parent company above
     * its longer-named relatives.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> searchSymbols(String query, int limit, String segment) {
        if (JournalMarketService.isDerivative(segment)) return market.searchUnderlyings(query, limit);
        return searchSymbols(query, limit);
    }

    public List<Map<String, Object>> searchSymbols(String query, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toUpperCase(Locale.ROOT);
        if (q.length() < 1) return out;
        int cap = Math.max(1, Math.min(limit, 50));
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT sym, name, seg FROM ("
              + "  SELECT DISTINCT UPPER(TRIM(COALESCE(underlying_symbol,''))) sym, "
              + "         COALESCE(trading_symbol,'') name, COALESCE(exchange_segment,'') seg "
              + "  FROM dhan_instruments "
              + "  WHERE UPPER(COALESCE(exchange_segment,'')) = 'NSE_EQ' "
              + "    AND UPPER(COALESCE(instrument,'')) = 'EQUITY' "
              + "    AND UPPER(TRIM(COALESCE(underlying_symbol,''))) LIKE ? "
              + ") t ORDER BY CASE WHEN sym LIKE ? THEN 0 ELSE 1 END, LENGTH(sym), sym "
              + "LIMIT " + cap)
                .setParameter(1, "%" + q + "%")
                .setParameter(2, q + "%")
                .getResultList();
            for (Object[] r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", str(r[0]));
                m.put("name", str(r[1]));
                m.put("segment", str(r[2]));
                out.add(m);
            }
        } catch (Exception e) {
            log.debug("[TradeJournal] Symbol search skipped: {}", e.getMessage());
        }
        return out;
    }

    /** Delete a manual entry. Only manual rows: a system trade is a record of something that happened. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> deleteManual(Long userId, long id) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            List<Object> entered = em.createNativeQuery(
                "SELECT SUBSTRING(COALESCE(NULLIF(signal_at,''),created_at),1,10) FROM trading_journal "
              + "WHERE id=?1 AND user_id=?2").setParameter(1, id).setParameter(2, userId).getResultList();
            final int[] n = {0};
            tx.executeWithoutResult(s -> n[0] = em.createNativeQuery(
                "DELETE FROM trading_journal WHERE id=? AND user_id=? AND COALESCE(is_manual,0)=1")
                .setParameter(1, id).setParameter(2, userId).executeUpdate());
            if (n[0] > 0) curveChanged(userId, entered.isEmpty() ? null : date(str(entered.get(0))));
            out.put("success", n[0] > 0);
            out.put("message", n[0] > 0 ? "Entry removed."
                : "Nothing removed. Only manual entries can be deleted - a system-generated trade "
                + "is a record of something that actually happened.");
        } catch (Exception e) {
            out.put("success", false);
            out.put("message", e.getMessage());
        }
        return out;
    }

    /** The journal as CSV, with the same filters the screen is showing. */
    @SuppressWarnings("unchecked")
    public byte[] exportCsv(Long userId, String from, String to, String symbol,
                            String strategy, String mode, String source, String status) {
        Map<String, Object> data = list(userId, from, to, symbol, strategy, mode, source, status, 2000);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data.getOrDefault("rows", List.of());
        StringBuilder csv = new StringBuilder("﻿");
        csv.append("TradeRakshak(TM) - Trade Journal\n");
        csv.append("Every trade: paper, real, manual, automated, stop-loss and trailing-stop exits.\n");
        csv.append("Charges are computed at Dhan's published rates. Net P&L is gross minus charges.\n");
        csv.append("Rows: ").append(rows.size()).append("\n\n");
        csv.append("Trade Ref,Trade Type,Account Type,Symbol,Sector,Strategy,Mode,Side,Product,Status,Qty,Filled,Pending,"
                 + "Entry Price,Exit Price,Stop Loss,Trailing SL,Target,Capital,Charges,Gross P&L,"
                 + "Net P&L,Return %,Exit Reason,Outcome,Manual,Broker Order ID,Signal At,"
                 + "Order Placed At,Executed At,Created At,Entry Remark,System Remarks\n");
        for (Map<String, Object> r : rows) {
            csv.append(q(r.get("tradeRef"))).append(',')
               .append(q(r.get("tradeTypeLabel"))).append(',')
               .append(q(r.get("accountTypeLabel"))).append(',')
               .append(q(r.get("symbol"))).append(',')
               .append(q(r.get("sector"))).append(',').append(q(r.get("strategyName"))).append(',')
               .append(q(r.get("tradingMode"))).append(',').append(q(r.get("tradeType"))).append(',')
               .append(q(r.get("productType"))).append(',').append(q(r.get("tradeStatus"))).append(',')
               .append(n(r.get("quantity"))).append(',').append(n(r.get("filledQty"))).append(',')
               .append(n(r.get("pendingQty"))).append(',')
               .append(n(r.get("buyPrice"))).append(',').append(n(r.get("sellPrice"))).append(',')
               .append(n(r.get("stopLoss"))).append(',').append(n(r.get("trailingStopLoss"))).append(',')
               .append(n(r.get("targetPrice"))).append(',').append(n(r.get("capitalUtilized"))).append(',')
               .append(n(r.get("charges"))).append(',').append(n(r.get("grossPnl"))).append(',')
               .append(n(r.get("netPnl"))).append(',').append(n(r.get("returnPct"))).append(',')
               .append(q(r.get("exitReason"))).append(',').append(q(r.get("outcome"))).append(',')
               .append(Boolean.TRUE.equals(r.get("isManual")) ? "Yes" : "No").append(',')
               .append(q(r.get("brokerOrderId"))).append(',').append(q(r.get("signalAt"))).append(',')
               .append(q(r.get("orderPlacedAt"))).append(',').append(q(r.get("executedAt"))).append(',')
               .append(q(r.get("createdAt"))).append(',').append(q(r.get("userRemarks"))).append(',')
               .append(q(r.get("systemRemarks"))).append('\n');
        }
        return csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private String toJson(Object o) {
        try { return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(o); }
        catch (Exception e) { return null; }
    }

    private static String q(Object v) {
        String s = v == null ? "" : String.valueOf(v);
        return s.contains(",") || s.contains("\"") || s.contains("\n")
            ? '"' + s.replace("\"", "\"\"").replace("\n", " ") + '"' : s;
    }
    private static String n(Object v) { return v == null ? "" : String.valueOf(v); }
    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
    private static double num(Object o) {
        if (o instanceof Number x) return x.doubleValue();
        try { return o == null || String.valueOf(o).isBlank() ? 0 : Double.parseDouble(String.valueOf(o)); }
        catch (Exception e) { return 0; }
    }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
    private static String firstNonBlank(String... v) { for (String x : v) if (x != null && !x.isBlank()) return x; return ""; }
    private static Object firstNonNull(Object a, Object b) { return a != null && !str(a).isBlank() ? a : b; }
    private static LocalDate date(String s) {
        try { return s == null || s.length() < 10 ? null : LocalDate.parse(s.trim().substring(0, 10)); }
        catch (Exception e) { return null; }
    }
    /** A whole number, or null when blank, fractional or not a number. */
    static Integer wholeNumber(Object o) {
        String t = str(o);
        if (t.isBlank()) return null;
        try {
            double d = Double.parseDouble(t);
            if (d != Math.rint(d) || Math.abs(d) > Integer.MAX_VALUE) return null;
            return (int) d;
        } catch (Exception e) { return null; }
    }
    private static double round(double v) { return Math.round(v * 100.0) / 100.0; }
}
