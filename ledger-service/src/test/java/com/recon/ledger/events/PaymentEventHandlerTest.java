package com.recon.ledger.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.recon.common.events.ChargebackRaised;
import com.recon.common.events.PaymentCaptured;
import com.recon.common.events.PaymentEvent;
import com.recon.common.events.RefundProcessed;
import com.recon.ledger.domain.Direction;
import com.recon.ledger.service.CurrencyMismatchException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@Testcontainers
class PaymentEventHandlerTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    PaymentEventHandler handler;

    @Autowired
    JdbcClient jdbc;

    /** Each test gets its own merchant, so its payable account starts empty. */
    String merchant;

    @BeforeEach
    void freshMerchant() {
        merchant = newMerchant(200, 1800); // 2% fee, 18% GST
    }

    @Test
    void captureBooksBankMerchantFeeAndGstInOneEntry() {
        var outcome = handler.handle(captured(merchant, 100_000));

        assertThat(outcome.duplicate()).isFalse();
        assertThat(lines(outcome.entryId())).containsExactlyInAnyOrder(
                new Line("bank_settlement_clearing", Direction.DEBIT, 100_000),
                new Line("merchant_payable:" + merchant + ":INR", Direction.CREDIT, 97_640),
                new Line("pg_fees", Direction.CREDIT, 2_000),
                new Line("gst_payable", Direction.CREDIT, 360));
    }

    @Test
    void feeAndGstAreRoundedHalfUp() {
        String premium = newMerchant(175, 1800);

        var outcome = handler.handle(captured(premium, 99_999));   // fee 1749.9825 → 1750, GST 315

        assertThat(lines(outcome.entryId())).containsExactlyInAnyOrder(
                new Line("bank_settlement_clearing", Direction.DEBIT, 99_999),
                new Line("merchant_payable:" + premium + ":INR", Direction.CREDIT, 97_934),
                new Line("pg_fees", Direction.CREDIT, 1_750),
                new Line("gst_payable", Direction.CREDIT, 315));
    }

    @Test
    void entryIsTraceableToThePayment() {
        var event = captured(merchant, 50_000);
        long entryId = handler.handle(event).entryId();

        assertThat(jdbc.sql("SELECT reference FROM journal_entries WHERE id = :id").param("id", entryId)
                .query(String.class).single()).isEqualTo("capture:" + event.paymentId());
        assertThat(jdbc.sql("SELECT entry_id FROM processed_events WHERE event_id = :id").param("id", event.eventId())
                .query(Long.class).single()).isEqualTo(entryId);
    }

    @Test
    void sameEventTwiceIsPostedOnce() {
        var event = captured(merchant, 100_000);

        var first = handler.handle(event);
        var second = handler.handle(event);

        assertThat(first.duplicate()).isFalse();
        assertThat(second.duplicate()).isTrue();
        assertThat(entriesFor(event)).isEqualTo(1);
        assertThat(merchantBalance(merchant)).isEqualTo(97_640);
    }

    @Test
    void sameEventDeliveredConcurrentlyIsPostedOnce() throws Exception {
        var event = captured(merchant, 100_000);
        int threads = 10;
        var start = new CountDownLatch(1);
        List<Future<PaymentEventHandler.Outcome>> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                Callable<PaymentEventHandler.Outcome> task = () -> {
                    start.await();
                    return handler.handle(event);
                };
                results.add(pool.submit(task));
            }
            start.countDown();
        }
        long posted = 0;
        for (var r : results) {
            if (!r.get().duplicate()) posted++;
        }
        assertThat(posted).isEqualTo(1);
        assertThat(entriesFor(event)).isEqualTo(1);
        assertThat(merchantBalance(merchant)).isEqualTo(97_640);
    }

    @Test
    void eachMerchantGetsItsOwnPayableAccount() {
        String other = newMerchant(200, 1800);

        handler.handle(captured(merchant, 100_000));
        handler.handle(captured(merchant, 100_000));
        handler.handle(captured(other, 50_000));

        assertThat(merchantBalance(merchant)).isEqualTo(2 * 97_640);
        assertThat(merchantBalance(other)).isEqualTo(48_820);
        assertThat(jdbc.sql("SELECT count(*) FROM accounts WHERE code = :c")
                .param("c", "merchant_payable:" + merchant + ":INR").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void zeroFeeMerchantHasNoFeeOrGstLines() {
        String free = newMerchant(0, 1800);

        var outcome = handler.handle(captured(free, 10_000));

        assertThat(lines(outcome.entryId())).containsExactlyInAnyOrder(
                new Line("bank_settlement_clearing", Direction.DEBIT, 10_000),
                new Line("merchant_payable:" + free + ":INR", Direction.CREDIT, 10_000));
    }

    @Test
    void unknownMerchantFailsAndLeavesNoTrace() {
        var event = captured("m_nobody_" + UUID.randomUUID(), 1_000);

        assertThatThrownBy(() -> handler.handle(event)).isInstanceOf(UnknownMerchantException.class);
        assertThat(claimed(event)).as("claim rolled back, so a redelivery is processed from scratch").isFalse();
    }

    @Test
    void failureWhilePostingRollsBackTheClaim() {
        var usd = new PaymentCaptured(UUID.randomUUID(), 1, Instant.now(), "pay_" + UUID.randomUUID(), merchant, 1_000, "USD");

        // the system accounts (bank, fees, GST) are INR only, so the ledger refuses the USD entry
        assertThatThrownBy(() -> handler.handle(usd)).isInstanceOf(CurrencyMismatchException.class);
        assertThat(claimed(usd)).isFalse();
    }

    @Test
    void feesBiggerThanThePaymentAreRejected() {
        String greedy = newMerchant(10_000, 1800);   // 100% fee + GST on top → merchant would owe us

        var event = captured(greedy, 1_000);
        assertThatThrownBy(() -> handler.handle(event)).isInstanceOf(InvalidPricingException.class);
        assertThat(claimed(event)).isFalse();
    }

    @Test
    void unsupportedVersionIsRejectedBeforeAnythingIsWritten() {
        var v2 = new PaymentCaptured(UUID.randomUUID(), 2, Instant.now(), "pay_" + UUID.randomUUID(), merchant, 1_000, "INR");

        assertThatThrownBy(() -> handler.handle(v2)).isInstanceOf(UnsupportedEventVersionException.class);
        assertThat(claimed(v2)).isFalse();
    }

    // ── refunds and chargebacks ──────────────────────────────────────────────

    @Test
    void fullRefundIsBorneByTheMerchantAndWeKeepTheFee() {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);

        var outcome = handler.handle(refund(capture, 100_000));

        assertThat(lines(outcome.entryId())).containsExactlyInAnyOrder(
                new Line("merchant_payable:" + merchant + ":INR", Direction.DEBIT, 100_000),
                new Line("bank_settlement_clearing", Direction.CREDIT, 100_000));
        assertThat(merchantBalance(merchant)).as("merchant now owes us fee + GST").isEqualTo(-2_360);
    }

    @Test
    void partialRefundsAreAllowedUpToTheCapturedAmount() {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);

        handler.handle(refund(capture, 70_000));
        handler.handle(refund(capture, 30_000));     // exactly at the limit: fine
        var oneTooMany = refund(capture, 1);

        assertThatThrownBy(() -> handler.handle(oneTooMany)).isInstanceOf(ExceedsCapturedAmountException.class);
        assertThat(claimed(oneTooMany)).isFalse();
        assertThat(merchantBalance(merchant)).isEqualTo(97_640 - 100_000);
    }

    @Test
    void refundOverWhatIsLeftIsRejected() {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);
        handler.handle(refund(capture, 70_000));

        assertThatThrownBy(() -> handler.handle(refund(capture, 40_000)))
                .isInstanceOf(ExceedsCapturedAmountException.class)
                .hasMessageContaining("captured 100000, already returned 70000");
    }

    @Test
    void chargebacksAndRefundsShareTheSameLimit() {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);
        handler.handle(refund(capture, 60_000));

        assertThatThrownBy(() -> handler.handle(chargeback(capture, 50_000)))
                .isInstanceOf(ExceedsCapturedAmountException.class);

        var outcome = handler.handle(chargeback(capture, 40_000));
        assertThat(lines(outcome.entryId())).containsExactlyInAnyOrder(
                new Line("merchant_payable:" + merchant + ":INR", Direction.DEBIT, 40_000),
                new Line("bank_settlement_clearing", Direction.CREDIT, 40_000));
    }

    @Test
    void refundOfAPaymentNeverCapturedIsRejected() {
        var neverCaptured = captured(merchant, 100_000);   // built, but never handled

        assertThatThrownBy(() -> handler.handle(refund(neverCaptured, 1)))
                .isInstanceOf(ExceedsCapturedAmountException.class)
                .hasMessageContaining("captured 0");
    }

    @Test
    void refundInAnotherCurrencyDoesNotUseTheInrCapture() {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);
        var usdRefund = new RefundProcessed(UUID.randomUUID(), 1, Instant.now(), capture.paymentId(), merchant, 100, "USD");

        assertThatThrownBy(() -> handler.handle(usdRefund)).isInstanceOf(ExceedsCapturedAmountException.class);
    }

    @Test
    void duplicateRefundIsGivenBackOnce() {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);
        var r = refund(capture, 10_000);

        handler.handle(r);
        assertThat(handler.handle(r).duplicate()).isTrue();
        assertThat(merchantBalance(merchant)).isEqualTo(97_640 - 10_000);
    }

    /** 10 different refunds of ₹300 race on a ₹1000 payment: exactly 3 may succeed, never 4. */
    @Test
    void concurrentRefundsNeverExceedTheCapture() throws Exception {
        var capture = captured(merchant, 100_000);
        handler.handle(capture);

        int threads = 10;
        var start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                var r = refund(capture, 30_000);
                Callable<Boolean> task = () -> {
                    start.await();
                    try {
                        handler.handle(r);
                        return true;
                    } catch (ExceedsCapturedAmountException rejected) {
                        return false;
                    }
                };
                results.add(pool.submit(task));
            }
            start.countDown();
        }
        long succeeded = 0;
        for (var f : results) {
            if (f.get()) succeeded++;
        }
        assertThat(succeeded).isEqualTo(3);
        assertThat(merchantBalance(merchant)).isEqualTo(97_640 - 90_000);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    record Line(String account, Direction direction, long amount) {
    }

    private List<Line> lines(long entryId) {
        return jdbc.sql("""
                        SELECT a.code, p.direction, p.amount FROM postings p JOIN accounts a ON a.id = p.account_id
                        WHERE p.entry_id = :id""")
                .param("id", entryId)
                .query((rs, n) -> new Line(rs.getString(1), Direction.valueOf(rs.getString(2)), rs.getLong(3)))
                .list();
    }

    private String newMerchant(int feeBps, int gstBps) {
        String id = "m_" + UUID.randomUUID();
        jdbc.sql("INSERT INTO merchant_pricing (merchant_id, fee_bps, gst_bps) VALUES (:m, :f, :g)")
                .param("m", id).param("f", feeBps).param("g", gstBps).update();
        return id;
    }

    private static PaymentCaptured captured(String merchantId, long amount) {
        return new PaymentCaptured(UUID.randomUUID(), 1, Instant.now(), "pay_" + UUID.randomUUID(), merchantId, amount, "INR");
    }

    private static RefundProcessed refund(PaymentCaptured c, long amount) {
        return new RefundProcessed(UUID.randomUUID(), 1, Instant.now(), c.paymentId(), c.merchantId(), amount, c.currency());
    }

    private static ChargebackRaised chargeback(PaymentCaptured c, long amount) {
        return new ChargebackRaised(UUID.randomUUID(), 1, Instant.now(), c.paymentId(), c.merchantId(), amount, c.currency());
    }

    private long entriesFor(PaymentCaptured event) {
        return jdbc.sql("SELECT count(*) FROM journal_entries WHERE reference = :r")
                .param("r", "capture:" + event.paymentId()).query(Long.class).single();
    }

    private boolean claimed(PaymentEvent event) {
        return jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = :id")
                .param("id", event.eventId()).query(Long.class).single() > 0;
    }

    /** Credits − debits on the merchant's payable account (a liability: what we owe them). */
    private long merchantBalance(String merchantId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(CASE p.direction WHEN 'CREDIT' THEN p.amount ELSE -p.amount END), 0)
                        FROM postings p JOIN accounts a ON a.id = p.account_id WHERE a.code = :c""")
                .param("c", "merchant_payable:" + merchantId + ":INR").query(Long.class).single();
    }
}
