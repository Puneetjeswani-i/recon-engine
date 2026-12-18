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

        List<LedgerTxn> toAggregate = new ArrayList<>();
        for (LedgerTxn t : txns) {
            String type = t.kind().bankType;
            if (t.merchantId() != null && mess.aggregatedMerchants().contains(t.merchantId())) {
                toAggregate.add(t);
                continue;
            }
            if (random.nextDouble() < mess.missingRate()) {
                issues.add(new InjectedIssue("MISSING", t.paymentId(), type, "not in the file"));
                continue;
            }
            // M10 kinds: like the M7 ones, they draw only when switched on, so older files stay the same
            if (mess.refundPendingRate() > 0 && t.kind() == LedgerTxn.Kind.REFUND
                    && random.nextDouble() < mess.refundPendingRate()) {
                issues.add(new InjectedIssue("REFUND_PENDING", t.paymentId(), type, "bank hasn't processed the refund yet"));
                continue;
            }
            if (mess.lateCutoffRate() > 0 && random.nextDouble() < mess.lateCutoffRate()) {
                var postedAt = java.time.LocalTime.of(23, 1 + random.nextInt(59));
                issues.add(new InjectedIssue("LATE_CUTOFF", t.paymentId(), type,
                        "posted " + postedAt + ", after the bank's 23:00 cut-off: in tomorrow's file"));
                continue;
            }
            boolean feeAsNet = mess.feeAsNetRate() > 0 && random.nextDouble() < mess.feeAsNetRate();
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
            if (feeAsNet) {
                long net = t.amount() - fee - gst;
                row = new BankRow(settles, null, bankRef, bankTxnDate, type, net, 0, 0, net);
                issues.add(new InjectedIssue("FEE_AS_NET", t.paymentId(), type,
                        "gross reported as " + BankConventions.rupees(net) + ": fee " + BankConventions.rupees(fee)
                                + " + GST " + BankConventions.rupees(gst) + " already taken off"));
            }
            rows.add(row);
            if (random.nextDouble() < mess.duplicateRate()) {
                rows.add(row);
                issues.add(new InjectedIssue("DUPLICATE", t.paymentId(), type, "sent twice"));
            }
        }
        aggregate(toAggregate, mess, random, rows, issues);
        return new Result(batch(rows, mess.batchSize()), issues);
    }

    /**
     * One line per (merchant, type, txn date): gross, fee and GST are the sums of the per-payment amounts (each fee
     * truncated per payment, as for itemized rows). A payment can be missing from its line; a delay moves the
     * whole line.
     */
    private static void aggregate(List<LedgerTxn> txns, MessConfig mess, Random random, List<BankRow> rows,
                                  List<InjectedIssue> issues) {
        record Group(String merchant, String type, LocalDate txnDate) {
        }
        java.util.Map<Group, List<LedgerTxn>> groups = new java.util.LinkedHashMap<>();
        for (LedgerTxn t : txns) {
            groups.computeIfAbsent(new Group(t.merchantId(), t.kind().bankType, t.txnDate()), g -> new ArrayList<>()).add(t);
        }
        groups.forEach((g, members) -> {
            String ref = BankConventions.merchantRef(g.merchant());
            boolean delayed = random.nextDouble() < mess.delayedRate();
            LocalDate settles = BankConventions.settlementDate(g.txnDate(), delayed, random);
            long gross = 0, fee = 0, gst = 0;
            for (LedgerTxn t : members) {
                if (random.nextDouble() < mess.missingRate()) {
                    issues.add(new InjectedIssue("MISSING", t.paymentId(), g.type(), "left out of " + ref));
                    continue;
                }
                long f = BankConventions.bankFee(t.amount(), g.type());
                gross += t.amount();
                fee += f;
                gst += BankConventions.bankGst(f);
                issues.add(new InjectedIssue("AGGREGATED", t.paymentId(), g.type(), "in " + ref + " " + g.txnDate()));
            }
            if (gross > 0) {
                if (delayed) {
                    issues.add(new InjectedIssue("DELAYED", ref, g.type(), "settles " + settles));
                }
                rows.add(new BankRow(settles, null, ref, g.txnDate(), g.type(), gross, fee, gst, gross - fee - gst));
            }
        });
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
