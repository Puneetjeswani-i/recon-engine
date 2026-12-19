package com.recon.recon.classify;

/** Suggests why a break happened, from the facts code established about it. */
public interface BreakClassifier {

    /** A short name for reports, e.g. "rules" or the model's name. */
    String name();

    Suggestion classify(Evidence evidence);
}
