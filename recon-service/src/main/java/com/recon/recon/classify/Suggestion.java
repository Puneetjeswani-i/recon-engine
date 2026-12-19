package com.recon.recon.classify;

/**
 * A classifier's answer for one break. Only a suggestion: a person still decides what to do about the break.
 *
 * @param confidence 0 to 1, as the classifier states it (for the model: what it wrote, not a measured probability)
 */
public record Suggestion(BreakCategory category, double confidence, String explanation) {
}
