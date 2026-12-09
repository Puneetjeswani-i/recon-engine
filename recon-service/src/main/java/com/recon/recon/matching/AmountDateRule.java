package com.recon.recon.matching;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ✍️ Rule 2: bank lines WITHOUT our reference (paymentId == null), matched on what's left: same type, same gross,
 * transaction dates at most {@link ReconRunService#WINDOW_DAYS} apart.
 *
 * <ul>
 *   <li>Only reference-less lines. A line that HAS our reference but wasn't matched exactly is not this rule's
 *       business: pairing it with some other payment of the same amount would be a confident lie.</li>
 *   <li>Match only when it is unambiguous BOTH ways: the line has exactly one candidate txn, and that txn is a
 *       candidate for exactly one reference-less line. Otherwise leave everything for a human.</li>
 *   <li>Confidence {@link #SAME_DAY} when the dates agree, {@link #NEXT_DAY} when they're a day apart.</li>
 * </ul>
 */
public class AmountDateRule implements MatchRule {

    static final double SAME_DAY = 0.9;
    static final double NEXT_DAY = 0.7;

    /** What must be equal. The date is checked separately: it may differ by the window. */
    record Key(String type, long amount) {
        static Key of(InternalTxn t) {
            return new Key(t.type(), t.amount());
        }

        static Key of(BankLine b) {
            return new Key(b.type(), b.gross());
        }
    }

    @Override
    public String name() {
        return "AMOUNT_DATE";
    }

    /** ✍️ Are the two transaction dates close enough? (type and amount are already equal: same Key) */
    static boolean withinWindow(InternalTxn t, BankLine b) {
        throw new UnsupportedOperationException("✍️ not written yet");
    }

    /** ✍️ SAME_DAY or NEXT_DAY. */
    static double confidence(InternalTxn t, BankLine b) {
        throw new UnsupportedOperationException("✍️ not written yet");
    }

    @Override
    public RuleResult apply(List<InternalTxn> internal, List<BankLine> bank) {
        // ✍️ your turn. Until then this rule places nothing: everything is left over.
        RuleResult result = new RuleResult();
        internal.forEach(result::leftover);
        bank.forEach(result::leftover);
        return result;
    }
}
