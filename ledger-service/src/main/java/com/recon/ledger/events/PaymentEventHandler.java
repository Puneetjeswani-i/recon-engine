package com.recon.ledger.events;

import static com.recon.ledger.domain.Posting.credit;
import static com.recon.ledger.domain.Posting.debit;

import com.recon.common.events.ChargebackRaised;
import com.recon.common.events.PaymentCaptured;
import com.recon.common.events.PaymentEvent;
import com.recon.common.events.RefundProcessed;
import com.recon.ledger.domain.Fees;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.domain.Posting;
import com.recon.ledger.persistence.LedgerRepository;
import com.recon.ledger.service.AccountNotFoundException;
import com.recon.ledger.service.LedgerService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns one payment event into one journal entry, exactly once.
 *
 * <p>Everything happens in ONE database transaction: claim the eventId → look up pricing → post the entry
 * → remember which entry the event produced. If anything fails, all of it rolls back, including the
 * claim, so the redelivered event is processed from scratch.
 */
@Service
public class PaymentEventHandler {

    static final String BANK = "bank_settlement_clearing";
    static final String FEES = "pg_fees";
    static final String GST = "gst_payable";

    private final PaymentEventRepository events;
    private final LedgerRepository accounts;
    private final LedgerService ledger;

    public PaymentEventHandler(PaymentEventRepository events, LedgerRepository accounts, LedgerService ledger) {
        this.events = events;
        this.accounts = accounts;
        this.ledger = ledger;
    }

    /** What happened to the event. {@code entryId} is null for a duplicate. */
    public record Outcome(boolean duplicate, Long entryId) {
        static Outcome posted(long entryId) {
            return new Outcome(false, entryId);
        }

        static final Outcome DUPLICATE = new Outcome(true, null);
    }

    @Transactional
    public Outcome handle(PaymentEvent event) {
        if (event.version() != 1) {
            throw new UnsupportedEventVersionException(event.getClass().getSimpleName(), event.version());
        }
        if (!events.tryClaim(event)) {
            return Outcome.DUPLICATE;
        }
        JournalEntry entry = switch (event) {
            case PaymentCaptured c -> capture(c);
            case RefundProcessed r -> moneyBack(r, "refund", "Refund");
            case ChargebackRaised cb -> moneyBack(cb, "chargeback", "Chargeback");
        };
        long entryId = ledger.post(entry);
        events.recordEntry(event, entryId);
        return Outcome.posted(entryId);
    }

    /**
     * ₹1000 capture for a merchant on 2%, GST 18% on the fee:
     * <pre>
     *   Dr bank_settlement_clearing   100,000   money is coming to us from the bank
     *   Cr merchant_payable:m:INR      97,640   what we owe the merchant
     *   Cr pg_fees                      2,000   our revenue
     *   Cr gst_payable                    360   what we owe the government
     * </pre>
     */
    private JournalEntry capture(PaymentCaptured c) {
        MerchantPricing pricing = events.findPricing(c.merchantId())
                .orElseThrow(() -> new UnknownMerchantException(c.merchantId()));

        long fee = Fees.percentOf(c.amount(), pricing.feeBps());
        long gst = Fees.percentOf(fee, pricing.gstBps());
        long toMerchant = c.amount() - fee - gst;
        if (toMerchant < 0) {
            throw new InvalidPricingException("fee " + fee + " + GST " + gst + " exceeds payment " + c.amount()
                    + " for merchant " + c.merchantId());
        }

        String cur = c.currency();
        List<Posting> postings = new ArrayList<>();
        postings.add(debit(system(BANK), c.amount(), cur));
        addCreditIfPositive(postings, events.merchantPayableAccount(c.merchantId(), cur), toMerchant, cur);
        addCreditIfPositive(postings, system(FEES), fee, cur);
        addCreditIfPositive(postings, system(GST), gst, cur);

        return JournalEntry.of("Payment captured " + c.paymentId(), "capture:" + c.paymentId(), postings);
    }

    /**
     * Refund or chargeback of ₹1000 on a payment captured for ₹1000. The merchant bears it all, and our
     * fee and GST are kept, so afterwards the merchant owes us ₹23.60 (their payable goes negative):
     * <pre>
     *   Dr merchant_payable:m:INR     100,000   we owe the merchant less
     *   Cr bank_settlement_clearing   100,000   money goes back out through the bank
     * </pre>
     * Rule: refunds + chargebacks of a payment never exceed what was captured.
     */
    private JournalEntry moneyBack(PaymentEvent e, String kind, String label) {
        String cur = e.currency();
        events.lockPayment(e.paymentId());

        long captured = events.capturedAmount(e.paymentId(), cur);
        long alreadyReturned = events.returnedAmount(e.paymentId(), cur);
        if (Math.addExact(alreadyReturned, e.amount()) > captured) {
            throw new ExceedsCapturedAmountException(label + " of " + e.amount() + " " + cur + " on " + e.paymentId()
                    + ": captured " + captured + ", already returned " + alreadyReturned);
        }

        long merchantAccount = events.merchantPayableAccount(e.merchantId(), cur);
        return JournalEntry.of(label + " " + e.paymentId(), kind + ":" + e.paymentId(), List.of(
                debit(merchantAccount, e.amount(), cur),
                credit(system(BANK), e.amount(), cur)));
    }

    /** A posting must be > 0 (a ₹0 line means nothing), so a 0% fee or 0% GST simply has no line. */
    private static void addCreditIfPositive(List<Posting> postings, long account, long amount, String currency) {
        if (amount > 0) {
            postings.add(credit(account, amount, currency));
        }
    }

    private long system(String code) {
        return accounts.findAccountByCode(code)
                .orElseThrow(() -> new AccountNotFoundException(code))
                .id();
    }
}
