package com.traderakshak.service.registration;

import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.LocalKeys;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The pure rules of registration and demo booking: field checks, passwords, slots, calendar file, masks, person check. */
class RegistrationRulesTest {

    private static Map<String, Object> valid() {
        Map<String, Object> b = new HashMap<>();
        b.put("kind", "RETAIL"); b.put("name", "Asha Rao"); b.put("email", "asha@example.com");
        b.put("mobile", "9876543210"); b.put("adult", true); b.put("terms", true);
        return b;
    }

    @Test
    void aCompleteFormHasNoErrors() {
        assertTrue(RegistrationService.fieldErrors(valid()).isEmpty());
        Map<String, Object> d = valid(); d.put("kind", "DISTRIBUTOR"); d.put("mobile", "+91 98765 43210");
        assertTrue(RegistrationService.fieldErrors(d).isEmpty());
    }

    @Test
    void eachFieldSaysWhatIsWrong() {
        Map<String, Object> b = valid();
        b.put("kind", "INSTITUTE"); b.put("name", "  "); b.put("email", "asha@"); b.put("mobile", "12345"); b.put("adult", false); b.put("terms", null);
        Map<String, String> e = RegistrationService.fieldErrors(b);
        assertEquals(Map.of(
            "kind", "Choose Retail or Distributor.",
            "name", "Enter your full name.",
            "email", "Enter a valid email address.",
            "mobile", "Enter a valid 10-digit Indian mobile number.",
            "adult", "You must be 18 or older to register.",
            "terms", "Please accept the terms and the privacy notice."), e);
    }

    @Test
    void theInstituteChoiceIsNotOffered() {
        Map<String, Object> b = valid(); b.put("kind", "INSTITUTE");
        assertTrue(RegistrationService.fieldErrors(b).containsKey("kind"));
    }

    @Test
    void mobileNumbersMustBeIndian() {
        for (String ok : List.of("9876543210", "6000000000", "+919876543210", "919876543210", "98765-43210"))
            assertEquals("", RegistrationService.fieldErrors(with("mobile", ok)).getOrDefault("mobile", ""), ok);
        for (String bad : List.of("5876543210", "987654321", "98765432101", "abcdefghij"))
            assertTrue(RegistrationService.fieldErrors(with("mobile", bad)).containsKey("mobile"), bad);
    }

    private static Map<String, Object> with(String k, Object v) { Map<String, Object> b = valid(); b.put(k, v); return b; }

    @Test
    void passwordRules() {
        assertEquals("Use at least 8 characters.", RegistrationService.passwordProblem("Ab1"));
        assertEquals("Add an upper-case letter.", RegistrationService.passwordProblem("abcdefg1"));
        assertEquals("Add a lower-case letter.", RegistrationService.passwordProblem("ABCDEFG1"));
        assertEquals("Add a number.", RegistrationService.passwordProblem("Abcdefgh"));
        assertNull(RegistrationService.passwordProblem("Abcdefg1"));
    }

    @Test
    void slotsAreFourADayMondayToSaturdayForFourteenDays() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 18, 9, 0);   // a Friday, 09:00 IST
        List<LocalDateTime> s = DemoBookingService.allSlots(now);
        assertTrue(s.stream().noneMatch(x -> x.getDayOfWeek() == DayOfWeek.SUNDAY));
        assertTrue(s.stream().allMatch(x -> x.isAfter(now.plusHours(2))), "no slot inside the lead time");
        assertTrue(s.stream().allMatch(x -> !x.toLocalDate().isAfter(now.toLocalDate().plusDays(14))));
        assertFalse(s.contains(LocalDateTime.of(2026, 12, 18, 10, 0)), "10:00 today is within 2 hours");
        assertTrue(s.contains(LocalDateTime.of(2026, 12, 18, 12, 0)));
        assertEquals(4, s.stream().filter(x -> x.toLocalDate().equals(now.toLocalDate().plusDays(1))).count());   // Saturday
        assertEquals(0, s.stream().filter(x -> x.toLocalDate().equals(now.toLocalDate().plusDays(2))).count());   // Sunday
        // 15 calendar days (today..+14) minus Sundays (20th, 27th): 3 today + 12 full days of 4.
        assertEquals(3 + 12 * 4, s.size());
    }

    @Test
    void theCalendarFileIsInUtc() {
        Map<String, Object> b = Map.of("ref_no", "DEMO-123456", "mode", "ONLINE", "slot_at", Timestamp.valueOf(LocalDateTime.of(2026, 12, 21, 15, 0)));
        String ics = DemoBookingService.ics(b);
        assertTrue(ics.contains("DTSTART:20261221T093000Z"), ics);   // 15:00 IST = 09:30 UTC
        assertTrue(ics.contains("DTEND:20261221T101500Z"));
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\n"));
        assertFalse(ics.toLowerCase().matches("(?s).*\\b(buy|sell|target|stop-loss)\\b.*"));
    }

    @Test
    void contactsAreMasked() {
        assertEquals("98xxxxx210", PreAccountMessages.mask("SMS", "9876543210"));
        assertEquals("as****@example.com", PreAccountMessages.mask("EMAIL", "asha@example.com"));
        assertEquals("a*@x.in", PreAccountMessages.mask("EMAIL", "a@x.in"));
    }

    @Test
    void codeMessagesSayExactlyWhatHappened() {
        assertEquals("That code is not right. Please check it and try again.", OtpService.message(OtpService.Result.WRONG));
        assertEquals("That code has expired. Ask for a new code.", OtpService.message(OtpService.Result.EXPIRED));
        assertEquals("Too many wrong tries. Please start again.", OtpService.message(OtpService.Result.TOO_MANY));
        assertNotEquals(OtpService.token(), OtpService.token());
        assertEquals(64, OtpService.tokenHash("x").length());
    }

    @Test
    void thePersonCheckTakesTheRightAnswerOnce() {
        LocalKeys keys = mock(LocalKeys.class);
        when(keys.jwtSecret()).thenReturn("test-secret-for-the-person-check-0123456789");
        BotCheck bot = new BotCheck(keys);
        Map<String, Object> c = bot.challenge();
        String q = (String) c.get("question");
        String[] n = q.replace("What is ", "").replace("?", "").split(" \\+ ");
        String right = String.valueOf(Integer.parseInt(n[0]) + Integer.parseInt(n[1]));
        String token = (String) c.get("token");
        assertThrows(TradeRakshakException.class, () -> bot.check(token, right + "1", ""));
        assertThrows(TradeRakshakException.class, () -> bot.check(token, right, "http://spam"), "the hidden field must stay empty");
        assertDoesNotThrow(() -> bot.check(token, right, ""));
        assertThrows(TradeRakshakException.class, () -> bot.check(token, right, ""), "used once");
        assertThrows(TradeRakshakException.class, () -> bot.check("x.y.z", "3", ""));
    }

    @Test
    void theAddressLimitStops() {
        BotCheck bot = new BotCheck(mock(LocalKeys.class));
        for (int i = 0; i < 3; i++) bot.limit("t", "1.2.3.4", 3, java.time.Duration.ofMinutes(5));
        assertThrows(TradeRakshakException.class, () -> bot.limit("t", "1.2.3.4", 3, java.time.Duration.ofMinutes(5)));
        assertDoesNotThrow(() -> bot.limit("t", "5.6.7.8", 3, java.time.Duration.ofMinutes(5)));
    }
}
