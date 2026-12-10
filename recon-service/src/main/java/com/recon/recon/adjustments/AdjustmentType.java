package com.recon.recon.adjustments;

/**
 * What an adjustment does, fixed by the kind of break (a maker picks neither accounts nor amount):
 * <pre>
 *   UNMATCHED_INTERNAL  bank never paid          WRITE_OFF       Dr recon_write_off         Cr bank_settlement_clearing
 *   UNMATCHED_BANK      bank paid, we never knew SUSPENSE        Dr bank_settlement_clearing Cr recon_suspense
 *   DUPLICATE           bank paid twice          REFUND_TO_BANK  Dr bank_settlement_clearing Cr bank_overpayment_payable
 * </pre>
 */
public enum AdjustmentType {
    WRITE_OFF("recon_write_off", "bank_settlement_clearing"),
    SUSPENSE("bank_settlement_clearing", "recon_suspense"),
    REFUND_TO_BANK("bank_settlement_clearing", "bank_overpayment_payable");

    public final String debitAccount;
    public final String creditAccount;

    AdjustmentType(String debitAccount, String creditAccount) {
        this.debitAccount = debitAccount;
        this.creditAccount = creditAccount;
    }

    public static AdjustmentType forBreakKind(String kind) {
        return switch (kind) {
            case "UNMATCHED_INTERNAL" -> WRITE_OFF;
            case "UNMATCHED_BANK" -> SUSPENSE;
            case "DUPLICATE" -> REFUND_TO_BANK;
            default -> throw new IllegalArgumentException("no adjustment for break kind " + kind);
        };
    }
}
