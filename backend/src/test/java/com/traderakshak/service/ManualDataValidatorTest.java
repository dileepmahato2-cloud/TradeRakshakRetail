package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.traderakshak.service.ManualDataValidator.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The gate between hand-typed numbers and the candle table that 25 other classes read.
 *
 * <p>Two properties are being protected. First, that an invalid bar is REJECTED WITH REASONS
 * rather than silently coerced into something that passes - a quietly "fixed" OHLC bar is worse
 * than a rejected one, because nothing tells anyone to go and look at it. Second, that
 * "cannot be checked" never becomes "wrong": a correction must stay possible on the day the
 * calendar is missing, which is often exactly the day it is needed.
 */
class ManualDataValidatorTest {

    private static final List<String> CAL = List.of("2026-11-20", "2026-11-23", "2026-11-24");

    private static Map<String, Object> candle() {
        Map<String, Object> m = new HashMap<>();
        m.put("symbol", "RELIANCE");
        m.put("exchange", "NSE");
        m.put("trade_date", "2026-11-23");
        m.put("timeframe", "1d");
        m.put("open", 100.0);
        m.put("high", 110.0);
        m.put("low", 95.0);
        m.put("close", 105.0);
        m.put("volume", 1_000_000);
        m.put("source", "NSE bhavcopy");
        return m;
    }

    private static Map<String, Object> result() {
        Map<String, Object> m = new HashMap<>();
        m.put("symbol", "RELIANCE");
        m.put("financial_year", "FY2026");
        m.put("period_label", "Q2");
        m.put("publication_date", "2026-10-20");
        m.put("period_end_date", "2026-09-30");
        m.put("statement_basis", "CONSOLIDATED");
        m.put("source_name", "Annual report");
        return m;
    }

    // ═══════════════════════ technical ═══════════════════════

    @Nested
    class Technical {

        @Test
        @DisplayName("a well-formed bar on a trading day passes")
        void happyPath() {
            Result r = validateTechnical(candle(), CAL);
            assertTrue(r.valid(), r.summary());
            assertTrue(r.errors().isEmpty());
        }

        @Test
        @DisplayName("High below Low is rejected")
        void highBelowLow() {
            Map<String, Object> m = candle();
            m.put("high", 90.0);
            m.put("low", 95.0);
            Result r = validateTechnical(m, CAL);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("High 90 is below Low 95"), r.summary());
        }

        @Test
        @DisplayName("Open or Close outside the High-Low range is rejected")
        void openCloseOutsideRange() {
            Map<String, Object> m = candle();
            m.put("open", 120.0);
            assertFalse(validateTechnical(m, CAL).valid(), "open above high must fail");

            m = candle();
            m.put("close", 90.0);
            Result r = validateTechnical(m, CAL);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("Close 90 is outside"), r.summary());
        }

        @Test
        @DisplayName("High equal to Low is valid - a locked-limit session is real")
        void flatBarIsValid() {
            Map<String, Object> m = candle();
            m.put("open", 100.0);
            m.put("high", 100.0);
            m.put("low", 100.0);
            m.put("close", 100.0);
            assertTrue(validateTechnical(m, CAL).valid(),
                "a session that never moved off one price is unusual, not invalid");
        }

        @Test
        @DisplayName("zero and negative prices are rejected")
        void nonPositivePrices() {
            for (double bad : new double[]{0.0, -1.0, -0.01}) {
                Map<String, Object> m = candle();
                m.put("close", bad);
                assertFalse(validateTechnical(m, CAL).valid(), "close=" + bad + " must fail");
            }
        }

        @Test
        @DisplayName("zero volume is ALLOWED, negative volume is not")
        void volumeRules() {
            Map<String, Object> m = candle();
            m.put("volume", 0);
            assertTrue(validateTechnical(m, CAL).valid(),
                "a listed instrument can trade nothing on a session; rejecting that would make "
              + "an honest zero unenterable");

            m = candle();
            m.put("volume", -5);
            Result r = validateTechnical(m, CAL);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("Volume cannot be negative"), r.summary());
        }

        @Test
        @DisplayName("a date the exchange did not trade is rejected")
        void nonTradingDay() {
            Map<String, Object> m = candle();
            m.put("trade_date", "2026-11-21");   // a Saturday, absent from the calendar
            Result r = validateTechnical(m, CAL);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("is not a trading day"), r.summary());
        }

        @Test
        @DisplayName("no calendar WARNS rather than failing - a missing check is not a fault")
        void missingCalendarWarnsOnly() {
            for (List<String> cal : List.of(List.<String>of())) {
                Result r = validateTechnical(candle(), cal);
                assertTrue(r.valid(), "the row must remain enterable: " + r.summary());
                assertFalse(r.warnings().isEmpty(), "but it must say the check did not run");
            }
            Result r = validateTechnical(candle(), null);
            assertTrue(r.valid(), r.summary());
            assertTrue(r.summary().contains("No exchange calendar"), r.summary());
        }

        @Test
        @DisplayName("a future trading date is rejected")
        void futureDate() {
            Map<String, Object> m = candle();
            String future = LocalDate.now().plusDays(3).toString();
            m.put("trade_date", future);
            Result r = validateTechnical(m, List.of(future));
            assertFalse(r.valid(), "even a listed trading day cannot be in the future");
            assertTrue(r.summary().contains("in the future"), r.summary());
        }

        @Test
        @DisplayName("missing mandatory fields are each named, not reported as one failure")
        void mandatoryFieldsAreNamed() {
            Result r = validateTechnical(new HashMap<>(), CAL);
            assertFalse(r.valid());
            for (String f : new String[]{"symbol", "exchange", "trade_date", "timeframe",
                                         "open", "high", "low", "close"}) {
                assertTrue(r.errors().stream().anyMatch(e -> e.field().equals(f)),
                    "expected an error naming " + f + "; got " + r.summary());
            }
        }

        @Test
        @DisplayName("text where a number belongs is rejected, quoting what was typed")
        void nonNumericPrice() {
            Map<String, Object> m = candle();
            m.put("close", "one hundred");
            Result r = validateTechnical(m, CAL);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("one hundred"),
                "the message must quote the offending input: " + r.summary());
        }

        @Test
        @DisplayName("a thousands separator is accepted rather than read as text")
        void commaSeparatedNumbers() {
            Map<String, Object> m = candle();
            m.put("volume", "1,250,000");
            assertTrue(validateTechnical(m, CAL).valid(),
                "spreadsheets export numbers with separators; rejecting those would fail every "
              + "bulk upload for a formatting choice");
        }

        @Test
        @DisplayName("VWAP outside the High-Low range is rejected")
        void vwapOutsideRange() {
            Map<String, Object> m = candle();
            m.put("vwap", 130.0);
            Result r = validateTechnical(m, CAL);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("volume-weighted average price cannot be"), r.summary());
        }

        @Test
        @DisplayName("delivery cannot exceed volume, nor the percentage exceed 100")
        void deliveryRules() {
            Map<String, Object> m = candle();
            m.put("volume", 1000);
            m.put("delivery_quantity", 1500);
            assertFalse(validateTechnical(m, CAL).valid(), "delivery above volume is impossible");

            m = candle();
            m.put("delivery_percentage", 140);
            assertFalse(validateTechnical(m, CAL).valid());
        }

        @Test
        @DisplayName("a missing source warns but does not block")
        void missingSourceWarns() {
            Map<String, Object> m = candle();
            m.remove("source");
            Result r = validateTechnical(m, CAL);
            assertTrue(r.valid(), r.summary());
            assertTrue(r.warnings().stream().anyMatch(w -> w.field().equals("source")));
        }
    }

    // ═══════════════════════ fundamental ═══════════════════════

    @Nested
    class Fundamental {

        @Test
        @DisplayName("a well-formed result passes")
        void happyPath() {
            Result r = validateFundamental(result());
            assertTrue(r.valid(), r.summary());
        }

        @Test
        @DisplayName("a missing publication date is rejected, naming look-ahead bias")
        void publicationDateRequired() {
            Map<String, Object> m = result();
            m.remove("publication_date");
            Result r = validateFundamental(m);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("look-ahead"), r.summary());
        }

        @Test
        @DisplayName("published before the period it reports on is rejected")
        void publishedBeforePeriodEnd() {
            Map<String, Object> m = result();
            m.put("publication_date", "2026-09-01");   // before the 30 Sep period end
            Result r = validateFundamental(m);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("before the period it reports on"), r.summary());
        }

        @Test
        @DisplayName("consolidated or standalone must be stated, and must be one of the two")
        void statementBasisRequired() {
            Map<String, Object> m = result();
            m.remove("statement_basis");
            assertFalse(validateFundamental(m).valid());

            m = result();
            m.put("statement_basis", "BOTH");
            Result r = validateFundamental(m);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("CONSOLIDATED or STANDALONE"), r.summary());
        }

        @Test
        @DisplayName("a loss is valid - negative PAT and cash flow must stay enterable")
        void lossesAreValid() {
            Map<String, Object> m = result();
            m.put("pat", -4200.0);
            m.put("eps", -12.5);
            m.put("cash_flow_operations", -800.0);
            assertTrue(validateFundamental(m).valid(),
                "loss-making and cash-burning companies are real; flagging them invalid would "
              + "make them unenterable");
        }

        @Test
        @DisplayName("revenue and assets cannot be negative")
        void impossibleNegatives() {
            for (String f : new String[]{"revenue", "total_assets", "borrowings"}) {
                Map<String, Object> m = result();
                m.put(f, -1.0);
                assertFalse(validateFundamental(m).valid(), f + " must not accept a negative");
            }
        }

        @Test
        @DisplayName("a shareholding breakdown summing past 100% is rejected")
        void shareholdingCannotExceedTheCompany() {
            Map<String, Object> m = result();
            m.put("promoter_holding", 60.0);
            m.put("fii_holding", 30.0);
            m.put("dii_holding", 25.0);
            Result r = validateFundamental(m);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("more than the company"), r.summary());
        }

        @Test
        @DisplayName("rounding in a filing is tolerated - 100.3% is not an error")
        void roundingToleranceOnShareholding() {
            Map<String, Object> m = result();
            m.put("promoter_holding", 50.11);
            m.put("fii_holding", 25.11);
            m.put("public_holding", 25.11);   // 100.33
            assertTrue(validateFundamental(m).valid(),
                "filings round each line, so an honest breakdown can sum slightly over 100");
        }

        @Test
        @DisplayName("pledge is measured against the promoter holding, not the company")
        void pledgeCannotExceedPromoterHolding() {
            Map<String, Object> m = result();
            m.put("promoter_holding", 40.0);
            m.put("promoter_pledge", 55.0);
            Result r = validateFundamental(m);
            assertFalse(r.valid());
            assertTrue(r.summary().contains("exceeds the promoter holding"), r.summary());

            // And a pledge within the holding is fine, and is NOT added to the 100% total.
            m = result();
            m.put("promoter_holding", 70.0);
            m.put("public_holding", 30.0);
            m.put("promoter_pledge", 65.0);
            assertTrue(validateFundamental(m).valid(), validateFundamental(m).summary());
        }
    }

    // ═══════════════════════ maker-checker ═══════════════════════

    @Nested
    class MakerChecker {

        @Test
        @DisplayName("the proposer cannot approve their own change")
        void proposerCannotSelfApprove() {
            String refusal = makerCheckerRefusal(true, 7L, null, 7L);
            assertNotNull(refusal);
            assertTrue(refusal.contains("cannot approve"), refusal);
        }

        @Test
        @DisplayName("nor can the submitter, where that is a different person")
        void submitterCannotApproveEither() {
            // Drafted by 7, submitted by 9, approved by 9 would satisfy the letter of
            // "not the author" while defeating the whole point of a second pair of eyes.
            String refusal = makerCheckerRefusal(true, 7L, 9L, 9L);
            assertNotNull(refusal);
            assertTrue(refusal.contains("submitted"), refusal);
        }

        @Test
        @DisplayName("a genuine second person may approve")
        void secondPersonMayApprove() {
            assertNull(makerCheckerRefusal(true, 7L, 7L, 11L));
            assertNull(makerCheckerRefusal(true, 7L, 9L, 11L));
        }

        @Test
        @DisplayName("with maker-checker off, self-approval is allowed")
        void makerCheckerCanBeOff() {
            assertNull(makerCheckerRefusal(false, 7L, 7L, 7L));
        }

        @Test
        @DisplayName("an unidentified approver is refused even with maker-checker off")
        void unknownApproverAlwaysRefused() {
            assertNotNull(makerCheckerRefusal(false, 7L, 7L, null),
                "an approval that cannot name its approver is not an audit trail");
            assertNotNull(makerCheckerRefusal(true, 7L, 7L, null));
        }
    }

    // ═══════════════════════ workflow ═══════════════════════

    @Nested
    class Workflow {

        @Test
        @DisplayName("the normal path is allowed end to end")
        void happyPath() {
            assertNull(transitionRefusal("DRAFT", "SUBMITTED"));
            assertNull(transitionRefusal("SUBMITTED", "PENDING_REVIEW"));
            assertNull(transitionRefusal("PENDING_REVIEW", "APPROVED"));
            assertNull(transitionRefusal("APPROVED", "IMPORTED"));
            assertNull(transitionRefusal("IMPORTED", "REVERSED"));
        }

        @Test
        @DisplayName("a rejection is final - it cannot be quietly approved later")
        void rejectionIsFinal() {
            String refusal = transitionRefusal("REJECTED", "APPROVED");
            assertNotNull(refusal);
            assertTrue(refusal.contains("final"), refusal);
            assertNotNull(transitionRefusal("REJECTED", "SUBMITTED"));
        }

        @Test
        @DisplayName("a reversal is final - re-importing would overwrite with no fresh approval")
        void reversalIsFinal() {
            assertNotNull(transitionRefusal("REVERSED", "IMPORTED"));
            assertNotNull(transitionRefusal("REVERSED", "APPROVED"));
        }

        @Test
        @DisplayName("a draft cannot skip straight to imported")
        void noSkippingApproval() {
            assertNotNull(transitionRefusal("DRAFT", "IMPORTED"));
            assertNotNull(transitionRefusal("DRAFT", "APPROVED"),
                "approval must be an explicit act, not a side effect of drafting");
            assertNotNull(transitionRefusal("SUBMITTED", "IMPORTED"));
        }

        @Test
        @DisplayName("an approval spotted as wrong can still be stopped before it is applied")
        void approvedCanStillBeRejected() {
            assertNull(transitionRefusal("APPROVED", "REJECTED"));
        }

        @Test
        @DisplayName("a no-op move is harmless, and an unknown status is refused by name")
        void edgeCases() {
            assertNull(transitionRefusal("APPROVED", "APPROVED"));
            String refusal = transitionRefusal("BANANA", "APPROVED");
            assertNotNull(refusal);
            assertTrue(refusal.contains("not a known status"), refusal);
        }
    }
}
