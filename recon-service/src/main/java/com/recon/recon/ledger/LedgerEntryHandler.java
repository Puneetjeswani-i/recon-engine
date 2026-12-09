package com.recon.recon.ledger;

import com.recon.common.events.EntryPosted;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps recon's copy of the ledger up to date from {@link EntryPosted} events.
 *
 * <p>Idempotent: inserts are ON CONFLICT DO NOTHING on eventId/entryId, so a redelivered event changes nothing.
 */
@Service
public class LedgerEntryHandler {

    static final String BANK = "bank_settlement_clearing";
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final JdbcClient jdbc;

    public LedgerEntryHandler(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public enum Outcome { STORED, REVERSAL, IGNORED, DUPLICATE }

    @Transactional
    public Outcome handle(EntryPosted e) {
        if (e.reversesEntryId() != null) {
            int n = jdbc.sql("""
                            INSERT INTO ledger_reversals (reversed_entry_id, reversal_entry_id) VALUES (:reversed, :reversal)
                            ON CONFLICT DO NOTHING""")
                    .param("reversed", e.reversesEntryId())
                    .param("reversal", e.entryId())
                    .update();
            return n == 1 ? Outcome.REVERSAL : Outcome.DUPLICATE;
        }
        Optional<Txn> txn = bankTxn(e);
        if (txn.isEmpty()) {
            return Outcome.IGNORED;   // e.g. a manual entry between two internal accounts
        }
        int n = jdbc.sql("""
                        INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date, merchant_id)
                        VALUES (:entry, :event, :payment, :kind, :amount, :currency, :date, :merchant)
                        ON CONFLICT DO NOTHING""")
                .param("entry", e.entryId())
                .param("event", e.eventId())
                .param("payment", txn.get().paymentId())
                .param("kind", txn.get().kind())
                .param("amount", txn.get().amount())
                .param("currency", txn.get().currency())
                .param("date", e.occurredAt().atZone(IST).toLocalDate())
                .param("merchant", txn.get().merchantId())
                .update();
        return n == 1 ? Outcome.STORED : Outcome.DUPLICATE;
    }

    record Txn(String kind, String paymentId, long amount, String currency, String merchantId) {
    }

    static final String MERCHANT_PAYABLE = "merchant_payable:";

    /**
     * capture:/refund:/chargeback: entries, reduced to their bank posting. The bank side is DEBIT for a capture
     * (the bank owes us) and CREDIT for money going back out; anything else is not a bank movement for recon.
     */
    static Optional<Txn> bankTxn(EntryPosted e) {
        String ref = e.reference();
        if (ref == null || !ref.contains(":")) {
            return Optional.empty();
        }
        String kind = ref.substring(0, ref.indexOf(':')).toUpperCase();
        String expectedDirection = switch (kind) {
            case "CAPTURE" -> "DEBIT";
            case "REFUND", "CHARGEBACK" -> "CREDIT";
            default -> null;
        };
        if (expectedDirection == null) {
            return Optional.empty();
        }
        return e.postings().stream()
                .filter(p -> p.accountCode().equals(BANK) && p.direction().equals(expectedDirection))
                .findFirst()
                .map(p -> new Txn(kind, ref.substring(ref.indexOf(':') + 1), p.amount(), p.currency(), merchantOf(e)));
    }

    /** From the merchant_payable:&lt;merchant&gt;:&lt;currency&gt; posting; null if the entry has none. */
    static String merchantOf(EntryPosted e) {
        return e.postings().stream()
                .map(EntryPosted.Line::accountCode)
                .filter(code -> code.startsWith(MERCHANT_PAYABLE))
                .map(code -> code.split(":")[1])
                .findFirst()
                .orElse(null);
    }

    /** For tests and runs: the IST business date of an instant. */
    static LocalDate businessDate(java.time.Instant instant) {
        return instant.atZone(IST).toLocalDate();
    }
}
