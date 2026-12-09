package com.recon.recon.matching;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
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
        // ✍️ your turn. Until then this rule places nothing: everything is left over.
        RuleResult result = new RuleResult();
        internal.forEach(result::leftover);
        bank.forEach(result::leftover);
        return result;
    }
}
