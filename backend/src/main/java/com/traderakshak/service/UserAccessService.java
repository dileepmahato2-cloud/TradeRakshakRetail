package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.AccessGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** The checks every user-management screen shares. See {@link AccessGuard} for who may manage whom. */
@Service @RequiredArgsConstructor
public class UserAccessService {

    public static final int MIN_PASSWORD = 8;
    public static final Set<String> STATUSES = Set.of("active", "inactive", "suspended", "pending", "locked");
    /** No look-alike characters: these get read out and typed. */
    private static final String LETTERS = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;

    /** Everyone this login may see in a user list. */
    public List<User> visibleTo(User actor) {
        return users.findAll().stream()
            .filter(u -> Objects.equals(u.getId(), actor.getId()) || AccessGuard.mayAdminister(actor, u)).toList();
    }

    /** The account, or "not found" both when it does not exist and when it is not this login's to manage. */
    public User require(User actor, Long id) {
        return (id == null ? Optional.<User>empty() : users.findById(id))
            .filter(u -> AccessGuard.mayAdminister(actor, u))
            .orElseThrow(() -> new TradeRakshakException("USR-404", "User not found or not yours to manage."));
    }

    public void requireAssignable(User actor, String role) {
        if (!AccessGuard.mayAssign(actor, role))
            throw new TradeRakshakException("USR-001", "Your login cannot give someone the role \"" + role + "\".");
    }

    /** An institute admin's people always belong to their own institute, whatever the request says. */
    public Long instituteFor(User actor, Long wanted, Long current) {
        if (!AccessGuard.operator(actor)) return actor.getInstitutionId();
        return wanted != null ? wanted : current != null ? current : actor.getInstitutionId();
    }

    /** Changing the role or status of {@code target}: never your own, and never the last super admin's. */
    public void requireSafeChange(User actor, User target, String newRole, String newStatus) {
        if (newStatus != null && !STATUSES.contains(newStatus.toLowerCase(Locale.ROOT)))
            throw new TradeRakshakException("USR-007", "Unknown status: " + newStatus);
        boolean role = newRole != null && !User.normalizeRole(newRole).equals(User.normalizeRole(target.getUserType()));
        boolean off = newStatus != null && !"active".equalsIgnoreCase(newStatus) && target.isEnabled();
        if (!role && !off) return;
        if (Objects.equals(actor.getId(), target.getId()))
            throw new TradeRakshakException("USR-008", "You cannot change the role of, or switch off, the login you are using.");
        if (target.isSuperAdmin() && target.isEnabled() && !otherActiveSuperAdmin(target.getId()))
            throw new TradeRakshakException("USR-009", "This is the only active super admin. Make another one first.");
    }

    public boolean otherActiveSuperAdmin(Long exceptId) {
        return users.findAll().stream().anyMatch(u -> u.isSuperAdmin() && u.isEnabled() && !Objects.equals(u.getId(), exceptId));
    }

    /** A password set for someone else, or by someone without two-factor: the password-only rules (15 or more). */
    public static String checkPassword(String password) {
        return com.traderakshak.security.PasswordPolicy.check(password, false);
    }

    /** A password chosen by its owner; 8 is enough once two-factor is on (design v5, section 5). */
    public static String checkPassword(String password, boolean mfaOn, String... hints) {
        return com.traderakshak.security.PasswordPolicy.check(password, mfaOn, hints);
    }

    /** One random password, shown once to the admin who asked. There is no shared default any more. */
    public static String temporaryPassword() {
        StringBuilder s = new StringBuilder("Tr@");
        for (int i = 0; i < 14; i++) s.append(LETTERS.charAt(RANDOM.nextInt(LETTERS.length())));   // 17 characters: above the 15 floor
        return s.toString();
    }
}
