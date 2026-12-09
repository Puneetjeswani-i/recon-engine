package com.recon.recon.matching;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ✍️ Rule 3: ONE aggregated bank line (bank_ref HDFC/MID/&lt;merchant&gt;) pays MANY of our transactions.
 *
 * <p>The group a line can pay: our not-yet-used txns with the same merchant, type and transaction date.
 * Finding which subset of n txns adds up to the line is 2ⁿ in general, so this rule only tries two things, both
 * O(n):
 * <ol>
 *   <li>the whole group adds up to the line's gross → all of them match ({@link #WHOLE_GROUP});</li>
 *   <li>the group is too big by exactly the amount of ONE txn, and only one txn has that amount → all but that
 *       one match ({@link #ALL_BUT_ONE}); that one stays unmatched (the bank didn't pay it).</li>
 * </ol>
 * Anything else is left for a human. Lines are tried biggest first.
 */
public class PayoutRule implements MatchRule {

    static final double WHOLE_GROUP = 0.95;
    static final double ALL_BUT_ONE = 0.8;

    /** Which of our txns one payout line can pay. */
    record Group(String merchantId, String type, java.time.LocalDate txnDate) {
        static Group of(InternalTxn t) {
            return new Group(t.merchantId(), t.type(), t.txnDate());
        }

        static Group of(BankLine b) {
            return new Group(b.merchantId(), b.type(), b.txnDate());
        }
    }

    @Override
    public String name() {
        return "PAYOUT";
    }

    @Override
    public boolean oneToMany() {
        return true;
    }

    @Override
    public RuleResult apply(List<InternalTxn> internal, List<BankLine> bank) {
        RuleResult result = new RuleResult();

        // our txns, grouped by (merchant, type, date); txns without a merchant can't be in a payout
        Map<Group, List<InternalTxn>> groups = new HashMap<>();
        for (InternalTxn t : internal) {
            if (t.merchantId() != null) groups.computeIfAbsent(Group.of(t), g -> new ArrayList<>()).add(t);
        }

        // payout lines only; the rest isn't ours
        List<BankLine> payouts = new ArrayList<>();
        for (BankLine b : bank) {
            if (b.merchantId() == null) result.leftover(b); else payouts.add(b);
        }
        payouts.sort(Comparator.comparingLong(BankLine::gross).reversed());   // biggest line first

        Set<InternalTxn> used = new HashSet<>();
        for (BankLine b : payouts) {
            List<InternalTxn> group = groups.getOrDefault(Group.of(b), List.of()).stream()
                    .filter(t -> !used.contains(t)).toList();
            long sum = group.stream().mapToLong(InternalTxn::amount).sum();
            long extra = sum - b.gross();          // how much MORE we expected than the bank paid

            List<InternalTxn> paid = null;
            double confidence = 0;
            if (!group.isEmpty() && extra == 0) {                  // ① everything adds up
                paid = group;
                confidence = WHOLE_GROUP;
            } else if (extra > 0) {                                 // ② one txn too many?
                List<InternalTxn> suspects = group.stream().filter(t -> t.amount() == extra).toList();
                if (suspects.size() == 1) {
                    paid = group.stream().filter(t -> t != suspects.get(0)).toList();
                    confidence = ALL_BUT_ONE;
                }
            }
            if (paid == null || paid.isEmpty()) {
                result.leftover(b);                // beyond our bound: a human decides
                continue;
            }
            for (InternalTxn t : paid) {
                result.match(t, b, confidence);
                used.add(t);
            }
        }
        internal.stream().filter(t -> !used.contains(t)).forEach(result::leftover);
        return result;
    }
}
