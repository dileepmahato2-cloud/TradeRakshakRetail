package com.traderakshak.config;

import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.service.UserAccessService;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Makes sure there is a way in, and only one.
 *
 * <p>The sample logins below have passwords printed in this file. They used to be re-created at
 * every start on every machine, a super admin among them. Now they are created only when
 * {@code SEED_DEMO_USERS=true} (a development machine). Otherwise a database with no usable super
 * admin gets one, with a password nobody else knows, written to {@code data/FIRST-LOGIN.txt}.
 * Existing logins are never changed, except by {@code DEACTIVATE_DEMO_ACCOUNTS=true}, which
 * switches off the sample logins still on their published password.
 */
@Component @RequiredArgsConstructor @Slf4j
public class DataInitializer implements ApplicationRunner {

    private final UserRepository repo;
    private final PasswordEncoder encoder;
    private final AppProperties props;
    @PersistenceContext private EntityManager em;

    // {email, name, password, userType, level, plan, segments}
    private static final List<Object[]> SEED_USERS = List.of(
        new Object[]{"superadmin@traderakshak.local","Super Admin","Admin@123",
                     "super_admin","super_admin","Elite","ALL"},
        new Object[]{"admin@algo.local","Platform Admin","Admin@123",
                     "platform_admin","platform_admin","Elite","ALL"},
        new Object[]{"l1admin@demo.local","L1 Admin","Admin@123",
                     "institution_admin","level_1","Pro","EQ-INT,EQ-SWG,EQ-POS"},
        new Object[]{"l2user@demo.local","L2 User","User@123",
                     "level_2","level_2","Pro","EQ-INT,EQ-SWG"},
        new Object[]{"l3viewer@demo.local","L3 Viewer","User@123",
                     "level_3","level_3","Starter","EQ-INT"},
        // New hierarchy users seeded by V4 migration
        new Object[]{"compliance@demo.local","Compliance Officer","User@123",
                     "compliance_officer","compliance_officer","Elite","ALL"},
        new Object[]{"analyst@demo.local","Research Analyst","User@123",
                     "research_analyst","research_analyst","Elite","ALL"},
        new Object[]{"support@demo.local","Support Executive","User@123",
                     "support_executive","support_executive","Starter","EQ-INT,EQ-SWG"},
        new Object[]{"trainer@demo.local","Trainer User","User@123",
                     "trainer","trainer","Pro","EQ-INT,EQ-SWG"},
        new Object[]{"salesmanager@demo.local","Sales Manager","User@123",
                     "sales_manager","sales_manager","Pro","EQ-INT,EQ-SWG"},
        new Object[]{"agentl2@demo.local","Agent L2 Demo","User@123",
                     "agent_l2","agent_l2","Starter","EQ-INT,EQ-SWG"},

        new Object[]{"academy@sta.demo","Academy Admin","Admin@123",
                     "institution_admin","level_1","Institutional","EQ-INT,EQ-SWG,EQ-POS"},
        new Object[]{"trainer@sta.demo","Rahul Sharma (Trainer)","User@123",
                     "trainer","trainer","Pro","EQ-INT,EQ-SWG,EQ-POS,FUT"},
        new Object[]{"student1@sta.demo","Priya Patel","User@123",
                     "paid_subscriber","level_2","Starter","EQ-INT,EQ-SWG"},
        new Object[]{"student2@sta.demo","Amit Kumar","User@123",
                     "paid_subscriber","level_2","Starter","EQ-INT,EQ-SWG"},
        new Object[]{"student3@sta.demo","Sneha Gupta","User@123",
                     "paid_subscriber","level_2","Pro","EQ-INT,EQ-SWG,EQ-POS"},
        new Object[]{"subscriber@demo.local","Paid Subscriber","User@123",
                     "paid_subscriber","level_2","Pro","EQ-INT,EQ-SWG"}
    );

    /** A password anyone can read in this file. */
    public static boolean isPublished(String password) { return SEED_USERS.stream().anyMatch(r -> r[2].equals(password)); }

    static final String SUPER_ADMIN_EMAIL = "superadmin@traderakshak.local";

    @Override @Transactional
    public void run(ApplicationArguments args) {
        seedDataWarehousePermissions();
        if (props.isSeedDemoUsers()) {
            log.warn("[Security] SEED_DEMO_USERS is on: sample logins with published passwords exist. Never use this on a server.");
            seedDemoUsers();
            return;
        }
        createFirstAdmin();
        if (props.isDeactivateDemoAccounts()) deactivateDemoAccounts();
        else {
            // Comparing a password takes a quarter of a second each, on purpose; not worth delaying the start for.
            Thread t = new Thread(this::warnAboutPublishedPasswords, "published-password-check");
            t.setDaemon(true);
            t.start();
        }
    }

    private static boolean usable(User u) {
        return u.isSuperAdmin() && u.isEnabled() && u.getPassword() != null && u.getPassword().startsWith("$2");
    }

    /** A new database, or one whose only super admin row is still a placeholder. */
    void createFirstAdmin() {
        if (repo.findAll().stream().anyMatch(DataInitializer::usable)) return;
        User existing = repo.findByEmail(SUPER_ADMIN_EMAIL).orElse(null);
        // A super admin with a real password who was switched off stays off.
        if (existing != null && existing.getPassword() != null && existing.getPassword().startsWith("$2")) {
            log.error("[Security] No active super admin exists. {} is switched off; set its status to active in the "
                + "database to get back in.", SUPER_ADMIN_EMAIL);
            return;
        }
        String set = props.getFirstAdminPassword();
        boolean chosen = set != null && set.trim().length() >= UserAccessService.MIN_PASSWORD;
        String password = chosen ? set.trim() : UserAccessService.temporaryPassword();
        // Written before the account is saved: a password nobody can read would lock the owner out.
        Path file = chosen ? null : writeFirstLogin(password);
        User u = existing != null ? existing : User.builder()
            .trUserId("TR-" + DateUtil.currentYear() + "-" + String.format("%06d", repo.countAll() + 1))
            .institutionId(1L).name("Super Admin").email(SUPER_ADMIN_EMAIL)
            .level("super_admin").plan("Elite").segments("ALL").createdAt(DateUtil.now()).build();
        u.setPassword(encoder.encode(password));
        u.setMustChangePassword(!chosen);     // it is in a file
        u.setRole("super_admin"); u.setUserType("super_admin"); u.setStatus("active");
        u.setUpdatedAt(DateUtil.now());
        repo.save(u);
        log.warn("[Security] First super admin ready: {}. {}", SUPER_ADMIN_EMAIL, chosen
            ? "The password is the FIRST_ADMIN_PASSWORD you set." : "The password is in " + file + ". Change it after signing in, then delete that file.");
    }

    private Path writeFirstLogin(String password) {
        Path f = Paths.get(props.getStorage().getDataDir()).toAbsolutePath().normalize().resolve("FIRST-LOGIN.txt");
        try {
            Files.createDirectories(f.getParent());
            Files.writeString(f, "TradeRakshak - first sign-in" + System.lineSeparator()
                + "Email:    " + SUPER_ADMIN_EMAIL + System.lineSeparator()
                + "Password: " + password + System.lineSeparator()
                + "Change this password after signing in, then delete this file." + System.lineSeparator());
            try { Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------")); }
            catch (UnsupportedOperationException windows) { /* the folder's own permissions apply */ }
            return f;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write the first password to " + f
                + ". Make that folder writable, or set FIRST_ADMIN_PASSWORD.", e);
        }
    }

    private List<User> onPublishedPassword() {
        List<User> out = new ArrayList<>();
        for (Object[] row : SEED_USERS) {
            repo.findByEmail((String) row[0]).filter(User::isEnabled)
                .filter(u -> u.getPassword() != null && u.getPassword().startsWith("$2"))
                .filter(u -> encoder.matches((String) row[2], u.getPassword()))
                .ifPresent(out::add);
        }
        return out;
    }

    void deactivateDemoAccounts() {
        List<User> found = onPublishedPassword();
        Set<Long> ids = found.stream().map(User::getId).collect(Collectors.toSet());
        boolean anotherAdmin = repo.findAll().stream().anyMatch(u -> usable(u) && !ids.contains(u.getId()));
        for (User u : found) {
            if (u.isSuperAdmin() && !anotherAdmin) {
                log.error("[Security] {} still has the published password. It is the only super admin, so it was left "
                    + "on. Sign in and change its password now.", u.getEmail());
                continue;
            }
            u.setStatus("inactive");
            u.setUpdatedAt(DateUtil.now());
            repo.save(u);
            log.warn("[Security] Sample login switched off: {}", u.getEmail());
        }
        log.info("[Security] DEACTIVATE_DEMO_ACCOUNTS finished. Remove the setting now.");
    }

    private void warnAboutPublishedPasswords() {
        try {
            List<String> open = onPublishedPassword().stream().map(User::getEmail).toList();
            if (!open.isEmpty()) log.warn("[Security] {} active login(s) still use a password printed in the source code: {}. "
                + "Change them, or start once with DEACTIVATE_DEMO_ACCOUNTS=true.", open.size(), String.join(", ", open));
        } catch (Exception e) {
            log.debug("[Security] Published-password check skipped: {}", e.getMessage());
        }
    }

    private void seedDemoUsers() {
        for (Object[] row : SEED_USERS) {
            String email=(String)row[0], name=(String)row[1], pass=(String)row[2];
            String utype=(String)row[3], level=(String)row[4], plan=(String)row[5], segs=(String)row[6];
            repo.findByEmail(email).ifPresentOrElse(u -> {
                if (u.getPassword().startsWith("$PLACEHOLDER") || !u.getPassword().startsWith("$2")) {
                    u.setPassword(encoder.encode(pass));
                    u.setUserType(utype); u.setRole(utype);
                    u.setUpdatedAt(DateUtil.now());
                    repo.save(u);
                    log.info("Password hashed + userType set for: {}", email);
                }
            }, () -> {
                long seq = repo.countAll() + 1;
                String tid = "TR-" + DateUtil.currentYear() + "-" + String.format("%06d", seq);
                repo.save(User.builder()
                    .trUserId(tid).institutionId(1L).name(name).email(email)
                    .password(encoder.encode(pass)).role(utype).userType(utype)
                    .level(level).plan(plan).segments(segs).status("active")
                    .mobile("9999999999").createdAt(DateUtil.now()).updatedAt(DateUtil.now()).build());
                log.info("Seed user created: {} ({})", tid, email);
            });
        }
        log.info("All seed users initialised.");
    }

    private void seedDataWarehousePermissions() {
        try {
            em.createNativeQuery("""
                INSERT INTO permissions(user_type, module, can_view, can_create, can_edit, can_delete, can_approve, can_export) VALUES
                ('super_admin', 'data_import', 1, 1, 1, 1, 1, 1),
                ('super_admin', 'data_warehouse', 1, 1, 1, 1, 1, 1),
                ('platform_admin', 'data_import', 1, 1, 1, 0, 1, 1),
                ('platform_admin', 'data_warehouse', 1, 1, 1, 0, 1, 1),
                ('admin', 'data_import', 1, 1, 1, 0, 0, 1),
                ('admin', 'data_warehouse', 1, 1, 1, 0, 0, 1),
                ('institution_admin', 'data_import', 1, 1, 0, 0, 0, 1),
                ('institution_admin', 'data_warehouse', 1, 1, 0, 0, 0, 1),
                ('research_analyst', 'data_import', 1, 1, 0, 0, 0, 1),
                ('research_analyst', 'data_warehouse', 1, 1, 0, 0, 0, 1)
                ON CONFLICT (user_type, module) DO UPDATE SET
                    can_view = EXCLUDED.can_view,
                    can_create = EXCLUDED.can_create,
                    can_edit = EXCLUDED.can_edit,
                    can_delete = EXCLUDED.can_delete,
                    can_approve = EXCLUDED.can_approve,
                    can_export = EXCLUDED.can_export
                """).executeUpdate();
            log.info("Data Warehouse permissions verified.");
        } catch (Exception e) {
            log.warn("Data Warehouse permission seed skipped: {}", e.getMessage());
        }
    }
}
// Note: the V2, V4 and V6 migrations insert these rows with a $PLACEHOLDER_BCRYPT$ password, which
// no typed password can match. They become usable only when SEED_DEMO_USERS is on.
