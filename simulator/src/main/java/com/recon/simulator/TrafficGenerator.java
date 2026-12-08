package com.recon.simulator;

import com.recon.common.events.ChargebackRaised;
import com.recon.common.events.PaymentCaptured;
import com.recon.common.events.PaymentEvent;
import com.recon.common.events.RefundProcessed;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Realistic payment traffic, one message at a time. Pure Java (no Kafka), so it's easy to test.
 *
 * <p>It only produces events the ledger SHOULD accept: refunds and chargebacks are always of a payment
 * already captured, and never give back more than is left of it. Duplicates are exact re-sends.
 */
public class TrafficGenerator {

    private static final long MIN_AMOUNT = 1_000;       // ₹10
    private static final long MAX_AMOUNT = 5_000_000;   // ₹50,000

    private final SimulatorProperties props;
    private final Random random;
    private final Clock clock;

    private final List<PaymentEvent> sent = new ArrayList<>();
    private final List<PaymentCaptured> captures = new ArrayList<>();
    private final Map<String, Long> refundable = new HashMap<>();   // paymentId → what can still be given back

    public TrafficGenerator(SimulatorProperties props, Clock clock) {
        this.props = props;
        this.random = props.seed() == 0 ? new Random() : new Random(props.seed());
        this.clock = clock;
    }

    public PaymentEvent next() {
        PaymentEvent event = pick();
        sent.add(event);
        return event;
    }

    private PaymentEvent pick() {
        double roll = random.nextDouble();
        if (!sent.isEmpty() && roll < props.duplicateRatio()) {
            return sent.get(random.nextInt(sent.size()));
        }
        roll -= props.duplicateRatio();
        if (roll < props.refundRatio()) {
            var refund = moneyBack(false);
            if (refund != null) return refund;
        }
        roll -= props.refundRatio();
        if (roll < props.chargebackRatio()) {
            var chargeback = moneyBack(true);
            if (chargeback != null) return chargeback;
        }
        return capture();
    }

    private PaymentCaptured capture() {
        String merchant = props.merchants().get(random.nextInt(props.merchants().size()));
        var c = new PaymentCaptured(uuid(), 1, clock.instant(), "pay_" + uuid(), merchant, amount(), "INR");
        captures.add(c);
        refundable.put(c.paymentId(), c.amount());
        return c;
    }

    /** null if there's nothing left to give back on the payment it picked. */
    private PaymentEvent moneyBack(boolean chargeback) {
        if (captures.isEmpty()) {
            return null;
        }
        PaymentCaptured c = captures.get(random.nextInt(captures.size()));
        long left = refundable.get(c.paymentId());
        if (left == 0) {
            return null;
        }
        // chargebacks are usually the full remaining amount; refunds are often partial
        long amount = chargeback || random.nextBoolean() ? left : 1 + (long) (random.nextDouble() * left);
        refundable.put(c.paymentId(), left - amount);
        return chargeback
                ? new ChargebackRaised(uuid(), 1, clock.instant(), c.paymentId(), c.merchantId(), amount, c.currency())
                : new RefundProcessed(uuid(), 1, clock.instant(), c.paymentId(), c.merchantId(), amount, c.currency());
    }

    /** Spread like real card payments: many small, few large (uniform on a log scale). */
    private long amount() {
        double logMin = Math.log(MIN_AMOUNT);
        double logMax = Math.log(MAX_AMOUNT);
        return Math.round(Math.exp(logMin + random.nextDouble() * (logMax - logMin)));
    }

    /** From the seeded Random, so a seed reproduces the exact same ids. */
    private UUID uuid() {
        return new UUID(random.nextLong(), random.nextLong());
    }
}
