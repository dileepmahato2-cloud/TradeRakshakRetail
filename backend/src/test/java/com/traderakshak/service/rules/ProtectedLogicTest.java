package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Protected logic (V135) must never reach a browser that may not read it.
 *
 * <p>Two kinds of check. The first is the decision itself, which is one method, so the truth table
 * is small and exact. The second reads the source: a leak here would not be a wrong answer from a
 * method but a line somewhere that puts the definition into a reply without asking, which no
 * behavioural test would catch until the day someone wrote it.
 */
class ProtectedLogicTest {

    private static final Path SRC = Path.of("src/main/java/com/traderakshak/service/rules/RuleStrategyService.java");

    private static User user(long id, boolean superAdmin) {
        User u = new User();
        u.setId(id);
        u.setUserType(superAdmin ? "super_admin" : "retail");
        return u;
    }

    private static RuleStrategyService.Saved scan(long ownerId, boolean isProtected) {
        return new RuleStrategyService.Saved(7L, ownerId, null, "A scan", "", "none",
            new ObjectMapper().createObjectNode(), "2026-12-21 10:00", isProtected);
    }

    @Test
    void anUnprotectedScanIsReadableByWhoeverItIsSharedWith() {
        assertTrue(RuleStrategyService.mayReadDefinition(user(2, false), scan(1, false)));
        assertTrue(RuleStrategyService.mayReadDefinition(user(1, false), scan(1, false)));
    }

    @Test
    void aProtectedScanIsReadableOnlyByItsOwnerAndASuperAdmin() {
        assertTrue(RuleStrategyService.mayReadDefinition(user(1, false), scan(1, true)), "its owner may read it");
        assertTrue(RuleStrategyService.mayReadDefinition(user(9, true), scan(1, true)), "a Super Admin may read it");
        assertFalse(RuleStrategyService.mayReadDefinition(user(2, false), scan(1, true)), "anyone else may not");
    }

    @Test
    void aProtectedScanIsNotReadableWithoutALogin() {
        assertFalse(RuleStrategyService.mayReadDefinition(null, scan(1, true)));
    }

    /**
     * Every place the definition is put into a reply must be inside the branch that checked whether
     * this login may read it. Written as a source check on purpose: the risk is a new line, not a
     * wrong answer from the line that is there.
     */
    @Test
    void theDefinitionIsOnlyEverPutIntoAReplyBehindTheCheck() throws Exception {
        String src = Files.readString(SRC);
        assertTrue(src.contains("mayReadDefinition"), "the check must exist");

        Matcher m = Pattern.compile("\\bm\\.put\\(\"definition\"").matcher(src);
        int found = 0;
        while (m.find()) {
            found++;
            // The guard must be the statement immediately governing this put.
            String before = src.substring(Math.max(0, m.start() - 220), m.start());
            assertTrue(before.contains("mayRead"),
                "a definition is put into a reply without the protected-logic check near it, at offset " + m.start());
        }
        assertEquals(1, found, "exactly one place should put a definition into a reply");
    }

    /** Cloning writes the definition into a scan the cloner owns, so it must be refused too. */
    @Test
    void cloningIsRefusedForLogicTheClonerMayNotRead() throws Exception {
        String src = Files.readString(SRC);
        int copy = src.indexOf("public Map<String, Object> copy(User u, long id)");
        assertTrue(copy > 0, "copy() must exist");
        String body = src.substring(copy, Math.min(src.length(), copy + 1400));
        assertTrue(body.contains("mayReadDefinition"),
            "copy() must refuse to clone a scan whose filters this login may not read");
    }
}
