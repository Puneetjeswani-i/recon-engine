package com.recon.banksim;

/**
 * Something the generator did on purpose, written to the truth file so recon (M6) can be checked against it.
 *
 * @param kind   MISSING (row left out), DUPLICATE (row sent twice), DELAYED (settled later than T+1),
 *               MANGLED_REF (bank's own reference instead of ours), DATE_SHIFTED (txn_date one day later),
 *               AGGREGATED (reported inside one merchant line, not on its own);
 *               M10: FEE_AS_NET (fee already taken off the gross), REFUND_PENDING (refund not processed yet),
 *               LATE_CUTOFF (after the bank's cut-off, in tomorrow's file)
 */
public record InjectedIssue(String kind, String paymentId, String type, String detail) {

    /** The break categories a classifier picks from (M10). */
    public enum Category { MDR_DEDUCTION, REFUND_PENDING, DUPLICATE, TIMING, UNKNOWN }

    /**
     * ✍️ The true cause of the break this issue makes: the answer key for the M10 eval. Empty for issues recon
     * matches anyway (DELAYED, MANGLED_REF, DATE_SHIFTED, AGGREGATED), because they make no break.
     */
    public java.util.Optional<Category> category() {
        return java.util.Optional.ofNullable(switch (kind) {
            case "FEE_AS_NET" -> Category.____1____;
            case "REFUND_PENDING" -> Category.REFUND_PENDING;
            case "DUPLICATE" -> Category.DUPLICATE;
            case "LATE_CUTOFF" -> Category.____2____;
            case "MISSING" -> Category.____3____;
            default -> ____4____;
        });
    }
}
