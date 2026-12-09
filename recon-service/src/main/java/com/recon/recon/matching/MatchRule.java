package com.recon.recon.matching;

import java.util.List;

/**
 * One step of the matching pipeline. It sees only what earlier rules left over, and must account for every
 * input exactly once: each internal txn and each bank line ends up in exactly one of match / duplicate /
 * leftover.
 */
public interface MatchRule {

    /** Short name stored with every result it produces, e.g. "EXACT". */
    String name();

    RuleResult apply(List<InternalTxn> internal, List<BankLine> bank);

    /** True if one bank line may pay MANY internal txns (a payout). Otherwise every match is one-to-one. */
    default boolean oneToMany() {
        return false;
    }
}
