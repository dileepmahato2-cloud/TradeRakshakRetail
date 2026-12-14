package com.traderakshak.security;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Encrypts, in place, broker logins that were stored before encryption existed. Runs at every start; nothing to do after the first. */
@Component @RequiredArgsConstructor @Slf4j
public class BrokerSecretUpgrade implements ApplicationRunner {

    static final List<String> COLUMNS = List.of("api_secret_enc", "access_token_enc", "totp_secret_enc", "dhan_pin_enc");

    private final SecretCipher cipher;
    @Value("${app.security.upgrade-on-start:true}") private boolean onStart;
    @PersistenceContext private EntityManager em;

    @Override @Transactional
    public void run(ApplicationArguments args) { if (onStart) upgrade(); }

    @SuppressWarnings("unchecked") @Transactional
    public int upgrade() {
        int done = 0;
        // Some of these columns are added by the application itself after the first start.
        List<String> present = em.createNativeQuery("SELECT column_name FROM information_schema.columns "
            + "WHERE table_schema=current_schema() AND table_name='broker_credentials'").getResultList();
        for (String col : COLUMNS) {
            if (!present.contains(col)) continue;
            List<Object[]> rows = em.createNativeQuery("SELECT id, " + col + " FROM broker_credentials WHERE COALESCE("
                + col + ",'')<>'' AND " + col + " NOT LIKE 'enc1:%'").getResultList();
            for (Object[] r : rows) {
                String old = String.valueOf(r[1]), next = cipher.encrypt(cipher.decrypt(old));
                // Only replace what still reads back the same, and only if nobody changed it meanwhile.
                if (next.isEmpty() || !cipher.decrypt(next).equals(cipher.decrypt(old))) continue;
                done += em.createNativeQuery("UPDATE broker_credentials SET " + col + "=?1 WHERE id=?2 AND " + col + "=?3")
                    .setParameter(1, next).setParameter(2, r[0]).setParameter(3, old).executeUpdate();
            }
        }
        if (done > 0) log.info("[Security] {} stored broker secret(s) encrypted.", done);
        return done;
    }
}
