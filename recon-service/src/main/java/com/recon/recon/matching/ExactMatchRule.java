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
        RuleResult result = new RuleResult();

        // 1. group OUR txns by key; a queue, because two refunds of ₹300 are two separate items
        Map<Key, Deque<InternalTxn>> waiting = new HashMap<>();
        for (InternalTxn t : internal) {
            waiting.computeIfAbsent(Key.of(t), k -> new ArrayDeque<>()).add(t);
        }

        // 2. remember which keys found at least one partner
        Set<Key> matchedKeys = new HashSet<>();

        for (BankLine b : bank) {
            Key key = Key.of(b);
            Deque<InternalTxn> candidates = waiting.get(key);
            if (candidates != null && !candidates.isEmpty()) {
                result.match(candidates.poll(), b);   // take ONE, it can't be used again
                matchedKeys.add(key);
            } else if (matchedKeys.contains(key)) {
                result.duplicate(b);                  // the bank said it again
            } else {
                result.leftover(b);                   // nothing like it on our side
            }
        }

        // 3. whatever is still waiting, the bank never reported
        waiting.values().forEach(queue -> queue.forEach(result::leftover));
        return result;
    }
}
