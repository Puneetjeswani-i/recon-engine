package com.recon.ledger.events;

import com.recon.common.events.PaymentEvent;
import java.util.List;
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

    // ── refunds and chargebacks ──────────────────────────────────────────────

    /**
     * Serializes all money-back events of one payment until this transaction ends, so two concurrent
     * refunds can't both read "nothing refunded yet" and both pass the limit check.
     * An advisory lock is a lock on a number we choose (here: a hash of the paymentId), not on a row.
     */
    public void lockPayment(String paymentId) {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:p, 0))) locked")
                .param("p", paymentId)
                .query(Integer.class)
                .single();
    }

    /** What the bank owes us for this payment's capture, in this currency (0 if not captured). */
    public long capturedAmount(String paymentId, String currency) {
        return bankTotal(List.of("capture:" + paymentId), "DEBIT", currency);
    }

    /** What has already been given back for this payment through refunds and chargebacks. */
    public long returnedAmount(String paymentId, String currency) {
        return bankTotal(List.of("refund:" + paymentId, "chargeback:" + paymentId), "CREDIT", currency);
    }

    private long bankTotal(List<String> references, String direction, String currency) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(p.amount), 0)
                        FROM postings p
                        JOIN journal_entries e ON e.id = p.entry_id
                        JOIN accounts a ON a.id = p.account_id
                        WHERE e.reference IN (:refs)
                          AND a.code = 'bank_settlement_clearing'
                          AND p.direction = :dir
                          AND p.currency = :cur""")
                .param("refs", references)
                .param("dir", direction)
                .param("cur", currency)
                .query(Long.class)
                .single();
    }
}
