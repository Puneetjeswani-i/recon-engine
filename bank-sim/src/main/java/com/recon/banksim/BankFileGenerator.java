package com.recon.banksim;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Turns what the ledger posted into what a messy bank would send: some rows missing, some twice, some late,
 * many transactions batched into one payout (UTR), amounts net of the bank's own fee.
 */
public final class BankFileGenerator {

    private static final DateTimeFormatter UTR_DATE = DateTimeFormatter.ofPattern("yyMMdd");

    public record Result(List<BankRow> rows, List<InjectedIssue> issues) {
    }

    private BankFileGenerator() {
    }

    public static Result generate(List<LedgerTxn> txns, MessConfig mess) {
        Random random = new Random(mess.seed());
        List<BankRow> rows = new ArrayList<>();
        List<InjectedIssue> issues = new ArrayList<>();

        for (LedgerTxn t : txns) {
            String type = t.kind().bankType;
            if (random.nextDouble() < mess.missingRate()) {
                issues.add(new InjectedIssue("MISSING", t.paymentId(), type, "not in the file"));
                continue;
            }
            boolean delayed = random.nextDouble() < mess.delayedRate();
            // the new kinds draw only when switched on, so older configs + seeds still give the same file
            LocalDate bankTxnDate = t.txnDate();
            if (mess.dateShiftRate() > 0 && random.nextDouble() < mess.dateShiftRate()) {
                bankTxnDate = bankTxnDate.plusDays(1);
                issues.add(new InjectedIssue("DATE_SHIFTED", t.paymentId(), type, "bank dated it " + bankTxnDate));
            }
            String bankRef = BankConventions.bankRef(t.paymentId(), bankTxnDate);
            if (mess.mangledRefRate() > 0 && random.nextDouble() < mess.mangledRefRate()) {
                bankRef = "HDFCREF" + "%09d".formatted(random.nextInt(1_000_000_000));
                issues.add(new InjectedIssue("MANGLED_REF", t.paymentId(), type, "bank wrote " + bankRef));
            }
            LocalDate settles = BankConventions.settlementDate(bankTxnDate, delayed, random);
            if (delayed) {
                issues.add(new InjectedIssue("DELAYED", t.paymentId(), type, "settles " + settles));
            }
            long fee = BankConventions.bankFee(t.amount(), type);
            long gst = BankConventions.bankGst(fee);
            var row = new BankRow(settles, null, bankRef, bankTxnDate, type, t.amount(), fee, gst, t.amount() - fee - gst);
            rows.add(row);
            if (random.nextDouble() < mess.duplicateRate()) {
                rows.add(row);
                issues.add(new InjectedIssue("DUPLICATE", t.paymentId(), type, "sent twice"));
            }
        }
        return new Result(batch(rows, mess.batchSize()), issues);
    }

    /**
     * Groups rows into payouts: per settlement date, up to {@code batchSize} rows share one UTR.
     * UTR format: {@code HDFCN<yyMMdd><7-digit sequence>}, e.g. HDFCN2612080000001.
     */
    static List<BankRow> batch(List<BankRow> rows, int batchSize) {
        List<BankRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(BankRow::settlementDate));   // stable: keeps ledger order within a day
        List<BankRow> out = new ArrayList<>(sorted.size());
        LocalDate day = null;
        int inBatch = 0;
        int sequence = 0;
        String utr = null;
        for (BankRow r : sorted) {
            if (!r.settlementDate().equals(day) || inBatch == batchSize) {
                day = r.settlementDate();
                inBatch = 0;
                utr = "HDFCN" + day.format(UTR_DATE) + "%07d".formatted(++sequence);
            }
            out.add(new BankRow(r.settlementDate(), utr, r.bankRef(), r.txnDate(), r.type(), r.gross(), r.fee(), r.gst(), r.net()));
            inBatch++;
        }
        return out;
    }
}
