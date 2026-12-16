package com.traderakshak.service.distribution;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Called wherever a payment becomes successful. The booking runs after that transaction commits, in its own,
 * so a payment that rolls back books nothing and a booking problem never undoes a payment.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentIncomeHook {

    private final DistributionService distribution;
    private final JdbcTemplate jdbc;

    /**
     * @param paymentRef unique per payment, e.g. "PAY-12" (payments) or the invoice number (payment_history)
     * @param base       received after discount, excluding GST
     */
    public void paid(long customerId, String planName, double base, String paymentRef) {
        Runnable run = () -> {
            try {
                // Earlier successful payments of this customer, in either payment table, not counting this one.
                Integer earlier = jdbc.queryForObject("SELECT "
                        + "(SELECT COUNT(*) FROM payments WHERE user_id = ? AND payment_status = 'success' AND COALESCE('PAY-' || id, '') <> ?) + "
                        + "(SELECT COUNT(*) FROM payment_history WHERE user_id = ? AND payment_status = 'success' AND COALESCE(invoice_number, '') <> ?)",
                    Integer.class, customerId, paymentRef, customerId, paymentRef);
                var r = distribution.bookPayment(customerId, planName, BigDecimal.valueOf(base), paymentRef, LocalDate.now(com.traderakshak.util.DateUtil.IST),
                    earlier == null ? 0 : earlier);
                log.info("[Distribution] Payment {}: {}", paymentRef, r);
            } catch (Exception e) {
                log.warn("[Distribution] Payment {} income not booked: {}", paymentRef, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { run.run(); }
            });
        } else run.run();
    }
}
