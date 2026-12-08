package com.recon.ledger.events;

import com.recon.common.events.PaymentEvent;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentEventRepository {

    private final JdbcClient jdbc;

    public PaymentEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims the event for this transaction. Returns false if it was already processed.
     * If another transaction is processing the same event right now, this waits for it to finish
     * (the PK row is locked), then returns false: the same trick as the Idempotency-Key in M2.
     */
    public boolean tryClaim(PaymentEvent event) {
        return jdbc.sql("""
                        INSERT INTO processed_events (event_id, event_type, payment_id)
                        VALUES (:id, :type, :payment)
                        ON CONFLICT (event_id) DO NOTHING""")
                .param("id", event.eventId())
                .param("type", event.getClass().getSimpleName())
                .param("payment", event.paymentId())
                .update() == 1;
    }

    public void recordEntry(PaymentEvent event, long entryId) {
        jdbc.sql("UPDATE processed_events SET entry_id = :entry WHERE event_id = :id")
                .param("entry", entryId)
                .param("id", event.eventId())
                .update();
    }

    public Optional<Long> entryOf(java.util.UUID eventId) {
        return jdbc.sql("SELECT entry_id FROM processed_events WHERE event_id = :id")
                .param("id", eventId)
                .query(Long.class)
                .optional();
    }

    public Optional<MerchantPricing> findPricing(String merchantId) {
        return jdbc.sql("SELECT merchant_id, fee_bps, gst_bps FROM merchant_pricing WHERE merchant_id = :m")
                .param("m", merchantId)
                .query((rs, n) -> new MerchantPricing(rs.getString(1), rs.getInt(2), rs.getInt(3)))
                .optional();
    }

    /**
     * The merchant's payable account for one currency, created on first use.
     * Code: {@code merchant_payable:<merchantId>:<currency>}. Safe if two transactions race to create it:
     * ON CONFLICT makes the loser wait and then use the winner's row.
     */
    public long merchantPayableAccount(String merchantId, String currency) {
        String code = "merchant_payable:" + merchantId + ":" + currency;
        jdbc.sql("""
                        INSERT INTO accounts (code, name, type, currency)
                        VALUES (:code, :name, 'LIABILITY', :currency)
                        ON CONFLICT (code) DO NOTHING""")
                .param("code", code)
                .param("name", "Owed to merchant " + merchantId)
                .param("currency", currency)
                .update();
        return jdbc.sql("SELECT id FROM accounts WHERE code = :code")
                .param("code", code)
                .query(Long.class)
                .single();
    }
}
