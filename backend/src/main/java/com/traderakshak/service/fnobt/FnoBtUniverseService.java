package com.traderakshak.service.fnobt;

import com.traderakshak.service.FnoVolumeSellService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The F&amp;O stock universe, read through the live scan's own query so the two screens cannot
 * disagree about who is in F&amp;O.
 *
 * <p><b>Historical eligibility does not exist, and this is the honest part of the module.</b>
 * {@code dhan_instruments} holds expiries from 2026-11-23 onward only - expired contracts are not
 * retained - so asking it which stocks were in F&amp;O in 2025 returns today's list. Every date
 * before that is therefore studied against today's universe, which includes stocks admitted since
 * and excludes any dropped. That is survivorship and look-ahead bias in the universe itself, it
 * cannot be fixed from data held here, and {@link #historicalEligibilityNote()} is carried onto
 * every result so a reader is never shown a figure without it.
 */
@Service
public class FnoBtUniverseService {

    @PersistenceContext
    private EntityManager em;

    /** Stocks with a live F&O contract today, with their sector where known. */
    public List<Map<String, Object>> current() { return asOf(LocalDate.now()); }

    /**
     * The universe as the instrument master can answer it for {@code day}. For any day before the
     * master's earliest expiry this is today's list - see the class note.
     */
    public List<Map<String, Object>> asOf(LocalDate day) {
        List<String> symbols = eligible(day);
        Map<String, String> sectors = sectors(symbols);
        List<Map<String, Object>> out = new ArrayList<>(symbols.size());
        for (String s : symbols) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", s);
            m.put("sector", sectors.get(s));
            out.add(m);
        }
        return out;
    }

    /** Just the symbols, which is what a run iterates. */
    public List<String> eligible(LocalDate day) {
        return FnoVolumeSellService.eligible(FnoVolumeSellService.contractRows(em, day));
    }

    /**
     * Constituent to industry, from {@code stock_index_membership} - the same source the live scan
     * and the Opportunity Scanner read. {@code stock_symbols} has no sector column, so this is the
     * only place the mapping exists; a second query against a column that is not there would have
     * failed the first time a screen asked for a sector.
     */
    @SuppressWarnings("unchecked")
    Map<String, String> sectors(List<String> symbols) {
        Map<String, String> out = new LinkedHashMap<>();
        if (symbols.isEmpty()) return out;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(symbol)), NULLIF(TRIM(COALESCE(industry,'')),'') FROM stock_index_membership "
              + "WHERE index_key = 'NIFTY_500' AND COALESCE(is_active,1) = 1").getResultList();
            for (Object[] r : rows) {
                if (r[1] == null) continue;
                out.put(String.valueOf(r[0]), String.valueOf(r[1]));
            }
        } catch (RuntimeException ignored) {
            // A sector is a label beside the symbol; losing it must not stop a study from running.
        }
        return out;
    }

    /** The earliest expiry the instrument master still holds; before it, eligibility is today's. */
    public LocalDate eligibilityKnownFrom() {
        Object v = em.createNativeQuery(
            "SELECT MIN(expiry_date) FROM dhan_instruments WHERE exchange_segment = 'NSE_FNO' "
          + "AND instrument IN ('FUTSTK','OPTSTK')").getSingleResult();
        return FnoBtCoverageService.toDate(v);
    }

    /** The sentence shown beside every result. Measured, so it stays true if the data changes. */
    public String historicalEligibilityNote() {
        LocalDate known = eligibilityKnownFrom();
        int n = eligible(LocalDate.now()).size();
        String from = known == null ? "an unknown date" : known.toString();
        return "Universe: the " + n + " stocks in F&O today, applied to past dates. The instrument "
             + "master holds expiries from " + from + " only, so eligibility before that date is not "
             + "stored and results include stocks that were not then in F&O.";
    }
}
