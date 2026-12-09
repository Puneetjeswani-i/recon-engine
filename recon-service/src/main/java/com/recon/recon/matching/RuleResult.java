package com.recon.recon.matching;

import java.util.ArrayList;
import java.util.List;

/** What one rule decided, plus what it left for the next rule. Rules fill it in through these methods. */
public final class RuleResult {

    /** @param confidence 1.0 = certain (our own reference); lower = a fuzzy rule's best judgement */
    public record Match(InternalTxn internal, BankLine bank, double confidence) {
        public Match(InternalTxn internal, BankLine bank) {
            this(internal, bank, 1.0);
        }
    }

    private final List<Match> matches = new ArrayList<>();
    private final List<BankLine> duplicates = new ArrayList<>();
    private final List<InternalTxn> leftoverInternal = new ArrayList<>();
    private final List<BankLine> leftoverBank = new ArrayList<>();

    /** These two are the same money movement, for certain. */
    public void match(InternalTxn internal, BankLine bank) {
        matches.add(new Match(internal, bank));
    }

    /** These two are probably the same money movement; how sure, from 0 (exclusive) to 1. */
    public void match(InternalTxn internal, BankLine bank, double confidence) {
        if (!(confidence > 0 && confidence <= 1)) {
            throw new IllegalArgumentException("confidence must be in (0, 1], was " + confidence);
        }
        matches.add(new Match(internal, bank, confidence));
    }

    /** The bank reported something we already matched, again. */
    public void duplicate(BankLine bank) {
        duplicates.add(bank);
    }

    /** This rule can't place it: the next rule gets a chance. */
    public void leftover(InternalTxn internal) {
        leftoverInternal.add(internal);
    }

    public void leftover(BankLine bank) {
        leftoverBank.add(bank);
    }

    public List<Match> matches() {
        return matches;
    }

    public List<BankLine> duplicates() {
        return duplicates;
    }

    public List<InternalTxn> leftoverInternal() {
        return leftoverInternal;
    }

    public List<BankLine> leftoverBank() {
        return leftoverBank;
    }
}
