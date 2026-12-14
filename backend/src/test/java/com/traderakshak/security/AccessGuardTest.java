package com.traderakshak.security;

import com.traderakshak.config.AppProperties;
import com.traderakshak.entity.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.access.AccessDeniedException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class AccessGuardTest {

    private static User user(long id, String type, long institute) {
        User u = User.builder().userType(type).role(type).institutionId(institute).status("active").build();
        u.setId(id);
        return u;
    }

    @Test
    void nobodyCanHandOutARoleAboveTheirOwn() {
        assertTrue(AccessGuard.mayAssign(user(1, "super_admin", 1), "super_admin"));
        assertFalse(AccessGuard.mayAssign(user(2, "platform_admin", 1), "super_admin"));
        assertFalse(AccessGuard.mayAssign(user(2, "platform_admin", 1), "platform_admin"));
        assertTrue(AccessGuard.mayAssign(user(2, "platform_admin", 1), "institution_admin"));
        User institute = user(3, "institution_admin", 1);
        for (String r : new String[]{"super_admin", "platform_admin", "admin", "institution_admin", "compliance_officer", ""})
            assertFalse(AccessGuard.mayAssign(institute, r), r);
        assertTrue(AccessGuard.mayAssign(institute, "trainer"));
        for (String r : new String[]{"trainer", "paid_subscriber", "free_trial", "support_executive"})
            assertFalse(AccessGuard.mayAssign(user(4, r, 1), "free_trial"), r);
    }

    @Test
    void anInstituteAdminStaysInsideTheirInstitute() {
        User admin = user(3, "institution_admin", 1);
        assertTrue(AccessGuard.mayAdminister(admin, user(5, "paid_subscriber", 1)));
        assertFalse(AccessGuard.mayAdminister(admin, user(6, "paid_subscriber", 2)));
        assertFalse(AccessGuard.mayAdminister(admin, user(7, "super_admin", 1)));
        assertFalse(admin.isAdmin(), "an institute admin does not run the platform");
    }

    @Test
    void aRecordBelongsToItsOwner() {
        assertTrue(AccessGuard.mayUse(user(5, "paid_subscriber", 1), 5L));
        assertFalse(AccessGuard.mayUse(user(5, "paid_subscriber", 1), 6L));
        assertFalse(AccessGuard.mayUse(user(5, "paid_subscriber", 1), null));
        assertTrue(AccessGuard.mayUse(user(1, "super_admin", 1), 6L));
        assertThrows(AccessDeniedException.class, () -> AccessGuard.requireOwner(null, 6L));
    }

    private static AppProperties props(Path dir, String jwt) {
        AppProperties p = new AppProperties();
        p.getJwt().setSecret(jwt);
        p.getSecurity().setKeyDir(dir.toString());
        return p;
    }

    @Test
    void aPublishedSignInSecretIsNeverUsed(@TempDir Path dir) {
        for (String s : new String[]{null, "", "short", "TR2026-DefaultKey-ChangeMe", "tr-v114-CHANGE-THIS-to-a-random-32chars-min",
            "TR2026-1234512345-SecureKey-TradeRakshak"}) assertTrue(LocalKeys.weak(s), String.valueOf(s));
        String own = new LocalKeys(props(dir, "TR2026-DefaultKey-ChangeMe")).jwtSecret();
        assertTrue(own.length() >= 60);
        assertTrue(Files.exists(dir.resolve("jwt.key")));
        assertEquals(own, new LocalKeys(props(dir, "")).jwtSecret(), "the same key after a restart");
        String strong = "k9Jq2mZx8Lw4Vt7Rb1Nc6Hd3Fs5Gy0Pa";
        assertEquals(strong, new LocalKeys(props(dir, strong)).jwtSecret());
    }

    @Test
    void brokerSecretsAreEncryptedAndOldOnesStillRead(@TempDir Path dir) {
        SecretCipher c = new SecretCipher(new LocalKeys(props(dir, "")));
        String a = c.encrypt("token-123"), b = c.encrypt("token-123");
        assertTrue(a.startsWith("enc1:"));
        assertNotEquals(a, b, "the same secret never looks the same twice");
        assertEquals("token-123", c.decrypt(a));
        assertEquals("token-123", c.decrypt(Base64.getEncoder().encodeToString("token-123".getBytes())));
        assertFalse(a.contains(Base64.getEncoder().encodeToString("token-123".getBytes())));
    }
}
