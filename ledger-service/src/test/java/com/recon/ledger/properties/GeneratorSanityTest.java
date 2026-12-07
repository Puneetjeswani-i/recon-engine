package com.recon.ledger.properties;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.Posting;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.statistics.Statistics;

/**
 * Tests for the TEST DATA. If a generator is wrong, every property built on it proves nothing,
 * so we check the generators independently, using BigInteger (which can't overflow) as the referee.
 */
class GeneratorSanityTest {

    @Property(tries = 2000)
    void splitAlwaysProducesPositivePartsThatAddUpExactly(
            @ForAll @LongRange(min = 1, max = 1_000_000) long total, @ForAll @IntRange(min = 1, max = 10) int parts) {
        if (parts > total) {
            return; // impossible to split; split() rejects this on purpose
        }
        List<Long> amounts = LedgerArbitraries.split(total, parts).sample();

        assertThat(amounts).hasSize(parts).allSatisfy(a -> assertThat(a).isPositive());
        assertThat(amounts.stream().mapToLong(Long::longValue).sum()).isEqualTo(total);
    }

    @Property(tries = 2000)
    void balancedGeneratorReallyBalancesInEveryCurrency(@ForAll("balanced") List<Posting> postings) {
        assertThat(postings).hasSizeGreaterThanOrEqualTo(2);
        netPerCurrency(postings).values().forEach(net -> assertThat(net).isEqualTo(BigInteger.ZERO));

        Statistics.label("currencies").collect(netPerCurrency(postings).size());
        Statistics.label("postings").collect(postings.size() <= 3 ? "2-3" : postings.size() <= 8 ? "4-8" : "9+");
    }

    @Property(tries = 2000)
    void unbalancedGeneratorReallyBreaksTheRule(@ForAll("unbalanced") List<Posting> postings) {
        boolean tooFew = postings.size() < 2;
        boolean someCurrencyOff = netPerCurrency(postings).values().stream().anyMatch(n -> n.signum() != 0);
        assertThat(tooFew || someCurrencyOff).as("generated entry is actually valid: %s", postings).isTrue();
    }

    @Example
    void splitRefusesImpossibleRequests() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> LedgerArbitraries.split(3, 5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Provide
    Arbitrary<List<Posting>> balanced() {
        return LedgerArbitraries.balancedPostings();
    }

    @Provide
    Arbitrary<List<Posting>> unbalanced() {
        return LedgerArbitraries.unbalancedPostings();
    }

    /** debits − credits per currency, computed with BigInteger so the referee itself can never overflow. */
    static Map<String, BigInteger> netPerCurrency(List<Posting> postings) {
        Map<String, BigInteger> net = new HashMap<>();
        for (Posting p : postings) {
            BigInteger amount = BigInteger.valueOf(p.amount());
            net.merge(p.currency(), p.direction() == Direction.DEBIT ? amount : amount.negate(), BigInteger::add);
        }
        return net;
    }
}
