package com.recon.ledger.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.recon.ledger.domain.Direction;
import com.recon.ledger.domain.JournalEntry;
import com.recon.ledger.domain.Posting;
import com.recon.ledger.domain.UnbalancedEntryException;
import java.util.List;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/** ✍️ M3 step 2: the double-entry rule as properties over 10,000 random entries each (blanks filled by Puneet). */
class JournalEntryProperties {

    // P1: every balanced entry is accepted, with its postings kept exactly as given
    @Property(tries = 10_000)
    void everyBalancedEntryIsAccepted(@ForAll("balanced") List<Posting> postings) {
        JournalEntry entry = JournalEntry.of("generated", null, postings);
        assertThat(entry.postings()).containsExactlyElementsOf(postings);
    }

    // P2: every unbalanced entry is rejected
    @Property(tries = 10_000)
    void everyUnbalancedEntryIsRejected(@ForAll("unbalanced") List<Posting> postings) {
        assertThatThrownBy(() -> JournalEntry.of("generated", null, postings))
                // Unbalanced → UnbalancedEntryException. But a currency total past Long.MAX_VALUE → ArithmeticException
                // from Math.addExact/subtractExact. jqwik found that case on its own (shrunk: Cr ~MAX/2 twice).
                .isInstanceOfAny(UnbalancedEntryException.class, ArithmeticException.class);
    }

    // P3: the mirror image of a balanced entry is also balanced (your M1 step-4 check question)
    @Property(tries = 10_000)
    void mirroredEntryIsAlsoAccepted(@ForAll("balanced") List<Posting> postings) {
        List<Posting> mirrored = postings.stream()
                .map(p -> new Posting(p.accountId(),
                        p.direction() == Direction.DEBIT ? Direction.CREDIT : Direction.DEBIT,
                        p.amount(), p.currency()))
                .toList();
        JournalEntry.of("reversal", null, mirrored); // must not throw
    }

    @Provide
    Arbitrary<List<Posting>> balanced() {
        return LedgerArbitraries.balancedPostings();
    }

    @Provide
    Arbitrary<List<Posting>> unbalanced() {
        return LedgerArbitraries.unbalancedPostings();
    }
}
