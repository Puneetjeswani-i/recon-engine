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
 *       business: pairing it with some other payment of the same amount would be a confident lie. Neither is an
 *       aggregated payout line (merchantId set): that's many payments, rule 3's job.</li>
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
        long days = ChronoUnit.DAYS.between(t.txnDate(), b.txnDate());   // can be negative!
        return Math.abs(days) <= ReconRunService.WINDOW_DAYS;
    }

    /** ✍️ SAME_DAY or NEXT_DAY. */
    static double confidence(InternalTxn t, BankLine b) {
        return t.txnDate().equals(b.txnDate()) ? SAME_DAY : NEXT_DAY;
    }

    @Override
    public RuleResult apply(List<InternalTxn> internal, List<BankLine> bank) {
        RuleResult result = new RuleResult();

        // index our txns by (type, amount)
        Map<Key, List<InternalTxn>> byKey = new HashMap<>();
        for (InternalTxn t : internal) byKey.computeIfAbsent(Key.of(t), k -> new ArrayList<>()).add(t);

        // 1. for each reference-less line: its candidates; for each txn: how many lines want it
        Map<BankLine, List<InternalTxn>> candidatesOf = new LinkedHashMap<>();
        Map<InternalTxn, Integer> wantedBy = new HashMap<>();
        for (BankLine b : bank) {
            if (b.paymentId() != null || b.merchantId() != null) {   // our reference, or a payout line (rule 3)
                result.leftover(b);
                continue;
            }
            List<InternalTxn> c = byKey.getOrDefault(Key.of(b), List.of()).stream()
                    .filter(t -> withinWindow(t, b)).toList();
            candidatesOf.put(b, c);
            c.forEach(t -> wantedBy.merge(t, 1, Integer::sum));
        }

        // 2. match only if the line has ONE candidate AND that txn is wanted by ONE line
        Set<InternalTxn> used = new HashSet<>();
        candidatesOf.forEach((b, c) -> {
            if (c.size() == 1 && wantedBy.get(c.get(0)) == 1) {
                InternalTxn t = c.get(0);
                result.match(t, b, confidence(t, b));
                used.add(t);
            } else {
                result.leftover(b);
            }
        });

        // 3. our txns nobody took
        internal.stream().filter(t -> !used.contains(t)).forEach(result::leftover);
        return result;
    }
}
