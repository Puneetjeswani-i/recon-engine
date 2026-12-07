package com.recon.ledger.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.statistics.Statistics;

/**
 * Properties of the WHOLE ledger (Postgres, transactions, snapshots, idempotency), each checked over
 * hundreds of random scenarios of up to 20 operations.
 */
class LedgerDatabaseProperties {

    private final LedgerHarness h = LedgerHarness.get();

    @AfterContainer
    static void stopDatabase() {
        LedgerHarness.shutdown();
    }

    /** Smoke property for the harness itself: any random story runs without an unexpected error. */
    @Property(tries = 200)
    void anyScenarioRunsWithoutUnexpectedErrors(@ForAll("scenarios") Scenario scenario) {
        Scenario.Result result = scenario.run(h, (slots, entriesSoFar) -> { });

        assertThat(result.entryIds()).hasSize(result.posts() + result.reversals());
        assertThat(result.entryIds()).doesNotHaveDuplicates();

        Statistics.label("ops").collect(scenario.ops().size() <= 5 ? "1-5" : scenario.ops().size() <= 12 ? "6-12" : "13-20");
        Statistics.label("has retry").collect(result.replays() > 0);
        Statistics.label("has refused double reversal").collect(result.refusedReversals() > 0);
    }

    /**
     * P4 — Money is conserved: across all accounts of one currency, total debits == total credits.
     * Money only moves between accounts; it is never created or destroyed, whatever the story.
     */
    @Property(tries = 300)
    void moneyIsConserved(@ForAll("scenarios") Scenario scenario) {
        Scenario.Result result = scenario.run(h, (slots, entriesSoFar) -> { });

        Map<String, Long> net = new HashMap<>();          // currency → debits − credits
        for (var e : result.slotToAccount().entrySet()) {
            String currency = Scenario.SLOT_CURRENCIES[e.getKey()];
            long[] dc = h.replay(e.getValue());
            net.merge(currency, dc[0] - dc[1], Long::sum);
        }
        assertThat(net.values()).allMatch(v -> v == 0L);
    }

    /**
     * P5 — The snapshot (account_balances) always equals a replay (SUM of postings), checked after EVERY
     * operation of the story, so a drift in the middle can't hide behind a later correction. ADR 0001.
     */
    @Property(tries = 300)
    void snapshotAlwaysEqualsReplay(@ForAll("scenarios") Scenario scenario) {
        scenario.run(h, (slots, entriesSoFar) -> {
            for (long id : slots.values()) {
                assertThat(h.snapshot(id))
                        .as("account %d after %d entries", id, entriesSoFar.size())
                        .containsExactly(h.replay(id));
            }
        });
    }

    /**
     * P6 — The past never changes: after every operation (post, retry, reversal, refused double reversal),
     * every entry that already existed — and its postings — is byte-for-byte what it was before.
     */
    @Property(tries = 300)
    void thePastNeverChanges(@ForAll("scenarios") Scenario scenario) {
        List<Long> before = new ArrayList<>();      // entries that existed after the previous op
        String[] printBefore = { h.fingerprint(List.of()) };  // array: a lambda can't reassign a local

        scenario.run(h, (slots, entriesSoFar) -> {
            assertThat(h.fingerprint(before)).isEqualTo(printBefore[0]);

            before.clear();
            before.addAll(entriesSoFar);
            printBefore[0] = h.fingerprint(before);
        });
    }

    @net.jqwik.api.Provide
    net.jqwik.api.Arbitrary<Scenario> scenarios() {
        return Scenario.scenarios();
    }
}
