package com.recon.recon.classify;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The facts code can establish about one break, exactly: what the rules baseline decides on and what the model
 * reads. No guessing in here: every field is a lookup or arithmetic.
 *
 * @param kind              UNMATCHED_INTERNAL (ours only), UNMATCHED_BANK (bank only) or DUPLICATE
 * @param type              SALE, REFUND or CHARGEBACK (the bank's names)
 * @param otherSideAmount   the amount on the OTHER side for the same payment and type, if there is a line there
 *                          that didn't match (a different amount); null if the other side has nothing
 * @param gapIsExpectedFee  the bank is short by exactly the fee + GST our contract allows on our amount
 * @param postedAt          when we posted it, in India time; only for our own transactions
 * @param afterBankCutoff   posted after the bank's end of day, so the bank books it on the next day
 * @param nextDayBankFileIn a bank file covering a later date has been imported
 */
public record Evidence(long breakId, String kind, String type, long amount, String paymentId, LocalDate txnDate,
                       Long otherSideAmount, boolean gapIsExpectedFee, LocalTime postedAt, boolean afterBankCutoff,
                       boolean nextDayBankFileIn) {

    /** The facts as short plain sentences, for the model's prompt and for people. */
    public String describe() {
        List<String> facts = new ArrayList<>();
        facts.add(switch (kind) {
            case "UNMATCHED_INTERNAL" -> "In our books but not matched to any bank line.";
            case "UNMATCHED_BANK" -> "On the bank's statement but not matched to anything in our books.";
            case "DUPLICATE" -> "A bank line that repeats one already matched to our transaction.";
            default -> "Break kind " + kind + ".";
        });
        facts.add("Type " + type + ", amount " + rupees(amount) + ", payment " + (paymentId == null ? "unknown" : paymentId)
                + ", date " + txnDate + ".");
        if (otherSideAmount != null) {
            String other = kind.equals("UNMATCHED_BANK") ? "our books" : "the bank's statement";
            facts.add("The same payment IS on " + other + ", but for " + rupees(otherSideAmount) + ".");
            facts.add(gapIsExpectedFee
                    ? "The bank's amount is lower than ours by exactly the fee plus GST our contract allows."
                    : "The difference is NOT the contracted fee plus GST.");
        } else if (!kind.equals("DUPLICATE")) {
            facts.add("Nothing for this payment on the other side.");
        }
        if (postedAt != null) {
            facts.add("We posted it at " + postedAt + " India time, "
                    + (afterBankCutoff ? "AFTER" : "before") + " the bank's daily cut-off.");
        }
        if (!kind.equals("UNMATCHED_BANK")) {
            facts.add(nextDayBankFileIn
                    ? "The bank's file for the next day has already been imported."
                    : "The bank's file for the next day has NOT been imported yet.");
        }
        return String.join("\n", facts);
    }

    static String rupees(long paise) {
        return "%d.%02d INR".formatted(paise / 100, paise % 100);
    }
}
