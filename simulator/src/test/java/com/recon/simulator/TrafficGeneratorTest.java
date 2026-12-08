package com.recon.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.common.events.ChargebackRaised;
import com.recon.common.events.PaymentCaptured;
import com.recon.common.events.PaymentEvent;
import com.recon.common.events.RefundProcessed;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrafficGeneratorTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC);

    static SimulatorProperties props(long seed) {
        return new SimulatorProperties(10_000, 0, List.of("m_demo", "m_premium"), 0.15, 0.02, 0.05, seed);
    }

    static List<PaymentEvent> generate(long seed, int n) {
        var gen = new TrafficGenerator(props(seed), CLOCK);
        List<PaymentEvent> events = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            events.add(gen.next());
        }
        return events;
    }

    @Test
    void neverGivesBackMoreThanWasCapturedAndNeverBeforeTheCapture() {
        Map<String, Long> left = new HashMap<>();
        Set<UUID> seen = new HashSet<>();
        for (PaymentEvent e : generate(1, 10_000)) {
            if (!seen.add(e.eventId())) {
                continue;   // duplicate re-send: the ledger skips it, so it doesn't count twice
            }
            switch (e) {
                case PaymentCaptured c -> left.put(c.paymentId(), c.amount());
                case RefundProcessed r -> left.merge(r.paymentId(), -r.amount(), Long::sum);
                case ChargebackRaised cb -> left.merge(cb.paymentId(), -cb.amount(), Long::sum);
            }
            assertThat(left.get(e.paymentId())).as("after %s", e).isNotNull().isNotNegative();
        }
    }

    @Test
    void duplicatesAreExactReSendsOfEarlierMessages() {
        List<PaymentEvent> events = generate(2, 10_000);
        Map<UUID, PaymentEvent> first = new HashMap<>();
        int duplicates = 0;
        for (PaymentEvent e : events) {
            PaymentEvent earlier = first.putIfAbsent(e.eventId(), e);
            if (earlier != null) {
                assertThat(e).isEqualTo(earlier);
                duplicates++;
            }
        }
        assertThat(duplicates).isBetween(300, 700);   // ~5%
    }

    @Test
    void mixLooksLikeTheConfiguredRatios() {
        Map<Class<?>, Integer> byType = new HashMap<>();
        generate(3, 10_000).forEach(e -> byType.merge(e.getClass(), 1, Integer::sum));

        assertThat(byType.get(PaymentCaptured.class)).isBetween(7_000, 8_500);
        assertThat(byType.get(RefundProcessed.class)).isBetween(1_000, 2_000);
        assertThat(byType.get(ChargebackRaised.class)).isBetween(100, 400);
    }

    @Test
    void amountsAreRealisticAndOnlyConfiguredMerchantsAppear() {
        for (PaymentEvent e : generate(4, 5_000)) {
            assertThat(e.merchantId()).isIn("m_demo", "m_premium");
            assertThat(e.currency()).isEqualTo("INR");
            if (e instanceof PaymentCaptured c) {
                assertThat(c.amount()).isBetween(1_000L, 5_000_000L);
            }
        }
    }

    @Test
    void sameSeedSameTraffic() {
        assertThat(generate(42, 500)).isEqualTo(generate(42, 500));
        assertThat(generate(42, 500)).isNotEqualTo(generate(43, 500));
    }
}
