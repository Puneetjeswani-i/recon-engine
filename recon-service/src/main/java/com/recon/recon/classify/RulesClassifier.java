package com.recon.recon.classify;

import org.springframework.stereotype.Component;

/**
 * The baseline: plain if-statements on the evidence, strongest sign first. The model has to beat this to be
 * worth its cost (~15 s of CPU per break, and answers that can be wrong in new ways).
 */
@Component
public class RulesClassifier implements BreakClassifier {

    @Override
    public String name() {
        return "rules";
    }

    @Override
    public Suggestion classify(Evidence e) {
        if (e.kind().equals("DUPLICATE")) {
            return new Suggestion(BreakCategory.DUPLICATE, 1.0, "The bank sent a line it had already sent.");
        }
        if (e.gapIsExpectedFee()) {
            return new Suggestion(BreakCategory.MDR_DEDUCTION, 1.0,
                    "Same payment on both sides; the bank is short by exactly the contracted fee plus GST.");
        }
        if (e.afterBankCutoff() && !e.nextDayBankFileIn()) {
            return new Suggestion(BreakCategory.TIMING, 0.9,
                    "Posted after the bank's cut-off and the next day's file isn't in yet.");
        }
        if (e.type().equals("REFUND") && e.kind().equals("UNMATCHED_INTERNAL") && e.otherSideAmount() == null) {
            return new Suggestion(BreakCategory.REFUND_PENDING, 0.8, "A refund the bank hasn't processed yet.");
        }
        return new Suggestion(BreakCategory.UNKNOWN, 0.5, "No known sign fits.");
    }
}
