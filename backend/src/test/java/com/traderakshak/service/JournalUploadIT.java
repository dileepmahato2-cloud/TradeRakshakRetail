package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Upload against the LOCAL database: check, record, upload again (skipped as duplicates), and
 * delete exactly the rows it wrote. Flyway off; nothing else is touched.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false", "volbreakout.entry930.enabled=false",
                                  "spring.flyway.enabled=false"})
class JournalUploadIT {

    @PersistenceContext EntityManager em;
    @Autowired JournalUploadService upload;
    @Autowired PlatformTransactionManager tm;

    @Test
    @SuppressWarnings("unchecked")
    void checkRecordAndSkipDuplicates() {
        String csv = "Symbol,Quantity,Entry Price,Entry Date,Exit Price,Exit Date,Account Type,Entry Remark\n"
                   + "ZZUPLOADTEST,10,100,2026-11-02,112.5,2026-11-09,PAPER,upload test win\n"
                   + "ZZUPLOADTEST,4,200,2026-11-03,190,2026-11-10,PAPER,upload test loss\n"
                   + "ZZUPLOADTEST,3,50,2026-11-04,,,PAPER,upload test open\n"
                   + "ZZUPLOADTEST,0,50,2026-11-04,,,PAPER,bad qty\n";
        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);
        long uid = ((Number) em.createNativeQuery("SELECT MIN(id) FROM users").getSingleResult()).longValue();
        try {
            Map<String, Object> dry = upload.upload(uid, 1L, "test", "t.csv", bytes, true);
            System.out.println("DRY  " + dry.get("message"));
            assertEquals(3, dry.get("valid"));
            assertEquals(1, dry.get("failed"));
            assertEquals(0L, count(uid), "a check records nothing");

            Map<String, Object> real = upload.upload(uid, 1L, "test", "t.csv", bytes, false);
            System.out.println("REAL " + real.get("message"));
            for (Map<String, Object> r : (List<Map<String, Object>>) real.get("rows")) System.out.println("  " + r);
            assertEquals(3, real.get("saved"));
            assertEquals(3L, count(uid));
            List<Object[]> rows = em.createNativeQuery(
                "SELECT quantity, buy_price, sell_price, net_profit_loss, trade_status, signal_at, executed_at "
              + "FROM trading_journal WHERE user_id = ? AND symbol = 'ZZUPLOADTEST' ORDER BY signal_at")
                .setParameter(1, uid).getResultList();
            for (Object[] r : rows) System.out.println("  DB " + java.util.Arrays.toString(r));

            Map<String, Object> again = upload.upload(uid, 1L, "test", "t.csv", bytes, false);
            System.out.println("AGAIN " + again.get("message"));
            assertEquals(0, again.get("saved"));
            assertEquals(3, again.get("skipped"));
            assertEquals(3L, count(uid));
        } finally {
            Integer del = new TransactionTemplate(tm).execute(s -> em.createNativeQuery(
                "DELETE FROM trading_journal WHERE user_id = ? AND symbol = 'ZZUPLOADTEST' AND is_manual = 1")
                .setParameter(1, uid).executeUpdate());
            System.out.println("CLEANUP deleted " + del);
        }
    }

    private long count(long uid) {
        return ((Number) em.createNativeQuery(
            "SELECT COUNT(*) FROM trading_journal WHERE user_id = ? AND symbol = 'ZZUPLOADTEST'")
            .setParameter(1, uid).getSingleResult()).longValue();
    }
}
