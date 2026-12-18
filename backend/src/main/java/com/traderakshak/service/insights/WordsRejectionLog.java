package com.traderakshak.service.insights;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.chart.ChartWords;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Counts forbidden-word refusals for Application Insights (Compliance risk "Forbidden words rejected").
 * The refusal itself is unchanged: the controllers still answer with the same message; this only writes
 * one audit row (action WORDS_REJECTED) for the signed-in login. The rejected text is not stored.
 */
@Component @RequiredArgsConstructor @Slf4j
public class WordsRejectionLog {

    public static final String ACTION = "WORDS_REJECTED";
    /** QswMessages refuses a Telegram message with this opening. */
    static final String QS_PREFIX = "The message contains the word";

    private final AuditLog audit;

    public static boolean isWordRefusal(RuntimeException e) {
        String m = e == null ? null : e.getMessage();
        return m != null && (m.equals(ChartWords.MESSAGE) || m.startsWith(QS_PREFIX));
    }

    /** Called from a controller's refusal path; never throws. */
    public void note(RuntimeException e, String where) {
        if (!isWordRefusal(e)) return;
        try {
            Authentication a = SecurityContextHolder.getContext().getAuthentication();
            User u = a != null && a.getPrincipal() instanceof User p ? p : null;
            if (u == null) return;
            audit.record(u, ACTION, "words", null, where, u.getInstitutionId(), Map.of("screen", where));
        } catch (Exception ex) {
            log.debug("Words refusal not logged: {}", ex.getMessage());
        }
    }
}
