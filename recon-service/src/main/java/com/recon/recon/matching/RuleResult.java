package com.recon.recon.matching;

import java.util.ArrayList;
import java.util.List;

/** What one rule decided, plus what it left for the next rule. Rules fill it in through these methods. */
public final class RuleResult {

    public record Match(InternalTxn internal, BankLine bank) {
    }

    private final List<Match> matches = new ArrayList<>();
    private final List<BankLine> duplicates = new ArrayList<>();
    private final List<InternalTxn> leftoverInternal = new ArrayList<>();
    private final List<BankLine> leftoverBank = new ArrayList<>();

    /** These two are the same money movement. */
    public void match(InternalTxn internal, BankLine bank) {
        matches.add(new Match(internal, bank));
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
