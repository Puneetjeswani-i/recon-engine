package com.recon.recon.matching;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ✍️ Rule 1: exact match on (paymentId, type, amount), ONE-TO-ONE.
 *
 * <ul>
 *   <li>Each internal txn pairs with at most one bank line, and vice versa. Two ledger refunds of ₹300 on one
 *       payment pair with two bank REFUND ₹300 lines; one ledger refund with two bank lines pairs once.</li>
 *   <li>A bank line whose key was already matched but has no internal txn left is a DUPLICATE
 *       (the bank reported the same thing twice).</li>
 *   <li>Anything else is a leftover for the next rule.</li>
 * </ul>
 * Bank lines are taken in the order given (file order), so the FIRST copy matches and the later one is the
 * duplicate.
 */
public class ExactMatchRule implements MatchRule {

    /** What has to be equal for an exact match. */
    record Key(String paymentId, String type, long amount) {
        static Key of(InternalTxn t) {
            return new Key(t.paymentId(), t.type(), t.amount());
        }

        static Key of(BankLine b) {
            return new Key(b.paymentId(), b.type(), b.gross());
        }
    }

    @Override
    public String name() {
        return "EXACT";
    }

    @Override
    public RuleResult apply(List<InternalTxn> internal, List<BankLine> bank) {
        // ✍️ your turn
        throw new UnsupportedOperationException("not written yet");
    }
}
