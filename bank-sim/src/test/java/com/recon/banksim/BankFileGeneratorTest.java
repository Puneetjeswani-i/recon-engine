package com.recon.banksim;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BankFileGeneratorTest {

    static final MessConfig MESS = MessConfig.exactOnly(42);

    /** 20,000 ledger transactions over two weeks: mostly captures, some refunds and chargebacks. */
    static List<LedgerTxn> ledger() {
        var random = new Random(1);
        List<LedgerTxn> txns = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            int roll = random.nextInt(100);
            var kind = roll < 85 ? LedgerTxn.Kind.CAPTURE : roll < 98 ? LedgerTxn.Kind.REFUND : LedgerTxn.Kind.CHARGEBACK;
            txns.add(new LedgerTxn(kind, "pay_" + UUID.randomUUID(), 1 + random.nextInt(5_000_000),
                    LocalDate.of(2026, 12, 1).plusDays(random.nextInt(14))));
        }
        return txns;
    }

    static final List<LedgerTxn> LEDGER = ledger();

    @Test
    void everyTransactionIsInTheFileExactlyAsOftenAsTheTruthFileSays() {
        var result = BankFileGenerator.generate(LEDGER, MESS);
        Map<String, Long> timesInFile = result.rows().stream()
                .collect(Collectors.groupingBy(r -> r.bankRef() + "|" + r.type(), Collectors.counting()));
        Map<String, String> issueOf = new HashMap<>();
        result.issues().stream().filter(i -> !i.kind().equals("DELAYED"))
                .forEach(i -> issueOf.put(i.paymentId() + "|" + i.type(), i.kind()));

        for (LedgerTxn t : LEDGER) {
            String key = BankConventions.bankRef(t.paymentId(), t.txnDate()) + "|" + t.kind().bankType;
            long expected = switch (issueOf.getOrDefault(t.paymentId() + "|" + t.kind().bankType, "NONE")) {
                case "MISSING" -> 0;
                case "DUPLICATE" -> 2;
                default -> 1;
            };
            assertThat(timesInFile.getOrDefault(key, 0L)).as(t.toString()).isEqualTo(expected);
        }
    }

    @Test
    void messinessIsRoughlyAsConfigured() {
        var issues = BankFileGenerator.generate(LEDGER, MESS).issues();
        Map<String, Long> byKind = issues.stream().collect(Collectors.groupingBy(InjectedIssue::kind, Collectors.counting()));

        assertThat(byKind.get("MISSING")).isBetween(140L, 260L);     // ~1% of 20,000
        assertThat(byKind.get("DUPLICATE")).isBetween(60L, 140L);    // ~0.5%
        assertThat(byKind.get("DELAYED")).isBetween(300L, 500L);     // ~2%
    }

    @Test
    void onlyDelayedRowsSettleAfterTheNormalDate() {
        var result = BankFileGenerator.generate(LEDGER, MESS);
        var delayed = result.issues().stream().filter(i -> i.kind().equals("DELAYED"))
                .map(i -> i.paymentId() + "|" + i.type()).collect(Collectors.toSet());
        var any = new Random();
        for (BankRow r : result.rows()) {
            LocalDate normal = BankConventions.settlementDate(r.txnDate(), false, any);
            String id = "pay_" + r.bankRef().substring("HDFC/yyMMdd/".length()).toLowerCase() + "|" + r.type();
            if (delayed.contains(id)) {
                assertThat(r.settlementDate()).isAfter(normal);
            } else {
                assertThat(r.settlementDate()).isEqualTo(normal);
            }
        }
    }

    @Test
    void amountsAddUp() {
        for (BankRow r : BankFileGenerator.generate(LEDGER, MESS).rows()) {
            assertThat(r.fee()).isEqualTo(BankConventions.bankFee(r.gross(), r.type()));
            assertThat(r.gst()).isEqualTo(BankConventions.bankGst(r.fee()));
            assertThat(r.net()).isEqualTo(r.gross() - r.fee() - r.gst());
        }
    }

    @Test
    void payoutsBatchRowsOfOneSettlementDate() {
        var rows = BankFileGenerator.generate(LEDGER, MESS).rows();
        Map<String, List<BankRow>> byUtr = rows.stream().collect(Collectors.groupingBy(BankRow::utr));

        assertThat(byUtr.size()).isGreaterThan(20);
        byUtr.forEach((utr, batch) -> {
            assertThat(utr).matches("HDFCN\\d{6}\\d{7}");
            assertThat(batch).hasSizeLessThanOrEqualTo(MESS.batchSize());
            assertThat(batch.stream().map(BankRow::settlementDate).distinct()).hasSize(1);
        });
    }

    @Test
    void csvLooksLikeABankWroteIt() {
        var rows = BankFileGenerator.generate(LEDGER.subList(0, 300), MESS).rows();
        String[] lines = BankCsv.write(rows).split("\n");

        assertThat(lines[0]).isEqualTo(BankCsv.HEADER);
        assertThat(lines).hasSize(rows.size() + 1);
        for (int i = 1; i < lines.length; i++) {
            assertThat(lines[i]).matches(
                    "\\d{2}-\\d{2}-\\d{4},HDFCN\\d{13},HDFC/\\d{6}/[0-9A-F-]+,\\d{2}-\\d{2}-\\d{4},(SALE|REFUND|CHARGEBACK)"
                            + "(,\\d+\\.\\d{2}){4}");
        }
    }

    @Test
    void sameSeedSameFile() {
        assertThat(BankCsv.write(BankFileGenerator.generate(LEDGER, MESS).rows()))
                .isEqualTo(BankCsv.write(BankFileGenerator.generate(LEDGER, MESS).rows()));
    }

    @Test
    void mangledRefsAndShiftedDatesAreInjectedAndRecorded() {
        var result = BankFileGenerator.generate(LEDGER, MessConfig.realistic(42));
        Map<String, Long> byKind = result.issues().stream().collect(Collectors.groupingBy(InjectedIssue::kind, Collectors.counting()));
        assertThat(byKind.get("MANGLED_REF")).isBetween(140L, 260L);    // ~1%
        assertThat(byKind.get("DATE_SHIFTED")).isBetween(140L, 260L);   // ~1%

        long hdfcRefs = result.rows().stream().filter(r -> r.bankRef().matches("HDFCREF\\d{9}")).count();
        long duplicatedMangled = result.issues().stream()
                .filter(i -> i.kind().equals("DUPLICATE"))
                .filter(d -> result.issues().stream().anyMatch(m -> m.kind().equals("MANGLED_REF")
                        && m.paymentId().equals(d.paymentId()) && m.type().equals(d.type())))
                .count();
        assertThat(hdfcRefs).as("one row per mangled txn, two if also duplicated").isEqualTo(byKind.get("MANGLED_REF") + duplicatedMangled);
    }

    @Test
    void aShiftedRowCarriesTheNextDayInItsDateAndItsReference() {
        var result = BankFileGenerator.generate(LEDGER, MessConfig.realistic(42));
        Map<String, LocalDate> ourDate = new HashMap<>();
        LEDGER.forEach(t -> ourDate.put(t.paymentId() + "|" + t.kind().bankType, t.txnDate()));
        var shifted = result.issues().stream().filter(i -> i.kind().equals("DATE_SHIFTED")).toList();
        var mangled = result.issues().stream().filter(i -> i.kind().equals("MANGLED_REF"))
                .map(i -> i.paymentId() + "|" + i.type()).collect(Collectors.toSet());
        int checked = 0;
        for (InjectedIssue i : shifted) {
            String key = i.paymentId() + "|" + i.type();
            if (mangled.contains(key)) continue;
            LocalDate next = ourDate.get(key).plusDays(1);
            String ref = BankConventions.bankRef(i.paymentId(), next);
            assertThat(result.rows()).anySatisfy(r -> {
                assertThat(r.bankRef()).isEqualTo(ref);
                assertThat(r.txnDate()).isEqualTo(next);
            });
            checked++;
        }
        assertThat(checked).isPositive();
    }

    @Test
    void anAggregatedMerchantGetsOneLinePerTypeAndDayAddingUpWhatWasPaid() {
        List<LedgerTxn> txns = new ArrayList<>();
        var random = new Random(5);
        for (int i = 0; i < 4_000; i++) {
            String merchant = i % 10 == 0 ? "m_agg" : "m_item";
            var kind = i % 7 == 0 ? LedgerTxn.Kind.REFUND : LedgerTxn.Kind.CAPTURE;
            txns.add(new LedgerTxn(kind, "pay_" + UUID.randomUUID(), 1 + random.nextInt(1_000_000),
                    LocalDate.of(2026, 12, 7).plusDays(i % 3), merchant));
        }

        var result = BankFileGenerator.generate(txns, MessConfig.exactOnly(9).aggregating("m_agg"));

        var payouts = result.rows().stream().filter(r -> r.bankRef().equals("HDFC/MID/M_AGG")).toList();
        assertThat(payouts).hasSize(6);                                   // 2 types × 3 days
        Map<String, String> missing = new HashMap<>();
        result.issues().stream().filter(i -> i.kind().equals("MISSING")).forEach(i -> missing.put(i.paymentId() + "|" + i.type(), "x"));
        for (BankRow p : payouts) {
            long expected = txns.stream()
                    .filter(t -> "m_agg".equals(t.merchantId()) && t.kind().bankType.equals(p.type()) && t.txnDate().equals(p.txnDate()))
                    .filter(t -> !missing.containsKey(t.paymentId() + "|" + t.kind().bankType))
                    .mapToLong(LedgerTxn::amount).sum();
            assertThat(p.gross()).isEqualTo(expected);
            assertThat(p.net()).isEqualTo(p.gross() - p.fee() - p.gst());
        }
        assertThat(result.rows()).noneMatch(r -> r.bankRef().contains("M_ITEM"));
        long aggregatedIssues = result.issues().stream().filter(i -> i.kind().equals("AGGREGATED")).count();
        long aggMissing = result.issues().stream().filter(i -> i.kind().equals("MISSING") && i.detail().contains("HDFC/MID")).count();
        assertThat(aggregatedIssues + aggMissing).isEqualTo(txns.stream().filter(t -> "m_agg".equals(t.merchantId())).count());
    }

    @Test
    void withTheNewKindsSwitchedOffTheFileIsExactlyAsBefore() {
        var off = new MessConfig(0.01, 0.005, 0.02, 0, 0, 500, 42);
        assertThat(BankFileGenerator.generate(LEDGER, off).issues())
                .noneMatch(i -> i.kind().equals("MANGLED_REF") || i.kind().equals("DATE_SHIFTED"));
        assertThat(off).isEqualTo(MessConfig.exactOnly(42));
    }

    // ---- M10: breaks with a known cause, for the classifier's eval

    @Test
    void theClassifierMessInjectsEveryCauseAndRecordsIt() {
        var result = BankFileGenerator.generate(LEDGER, MessConfig.forClassifier(42));
        Map<String, Long> byKind = result.issues().stream()
                .collect(Collectors.groupingBy(InjectedIssue::kind, Collectors.counting()));

        assertThat(byKind).containsOnlyKeys("MISSING", "DUPLICATE", "FEE_AS_NET", "REFUND_PENDING", "LATE_CUTOFF");
        byKind.values().forEach(n -> assertThat(n).isGreaterThan(30));
    }

    @Test
    void aPendingRefundIsAlwaysARefundAndIsLeftOut() {
        var result = BankFileGenerator.generate(LEDGER, MessConfig.forClassifier(42));
        Map<String, LedgerTxn> byPayment = LEDGER.stream().collect(Collectors.toMap(LedgerTxn::paymentId, t -> t));
        var inFile = result.rows().stream().map(BankRow::bankRef).collect(Collectors.toSet());

        result.issues().stream().filter(i -> i.kind().equals("REFUND_PENDING")).forEach(i -> {
            LedgerTxn t = byPayment.get(i.paymentId());
            assertThat(t.kind()).isEqualTo(LedgerTxn.Kind.REFUND);
            assertThat(inFile).doesNotContain(BankConventions.bankRef(t.paymentId(), t.txnDate()));
        });
    }

    @Test
    void aFeeAsNetLineReportsTheNetAsIfItWereTheGross() {
        var result = BankFileGenerator.generate(LEDGER, MessConfig.forClassifier(42));
        Map<String, LedgerTxn> byPayment = LEDGER.stream().collect(Collectors.toMap(LedgerTxn::paymentId, t -> t));
        Map<String, BankRow> rowByRef = result.rows().stream()
                .collect(Collectors.toMap(r -> r.bankRef() + "|" + r.type(), r -> r, (a, b) -> a));

        result.issues().stream().filter(i -> i.kind().equals("FEE_AS_NET")).forEach(i -> {
            LedgerTxn t = byPayment.get(i.paymentId());
            BankRow row = rowByRef.get(BankConventions.bankRef(t.paymentId(), t.txnDate()) + "|" + i.type());
            long fee = BankConventions.bankFee(t.amount(), i.type());
            long expectedNet = t.amount() - fee - BankConventions.bankGst(fee);
            assertThat(row.gross()).isEqualTo(expectedNet);
            assertThat(row.fee()).isZero();
            assertThat(row.net()).isEqualTo(expectedNet);
        });
    }

    @Test
    void everyBreakMakingIssueHasATrueCategoryAndTheOthersHaveNone() {
        assertThat(new InjectedIssue("FEE_AS_NET", "p", "SALE", "").category()).contains(InjectedIssue.Category.MDR_DEDUCTION);
        assertThat(new InjectedIssue("REFUND_PENDING", "p", "REFUND", "").category()).contains(InjectedIssue.Category.REFUND_PENDING);
        assertThat(new InjectedIssue("DUPLICATE", "p", "SALE", "").category()).contains(InjectedIssue.Category.DUPLICATE);
        assertThat(new InjectedIssue("LATE_CUTOFF", "p", "SALE", "").category()).contains(InjectedIssue.Category.TIMING);
        assertThat(new InjectedIssue("MISSING", "p", "SALE", "").category()).contains(InjectedIssue.Category.UNKNOWN);
        for (String matchedAnyway : List.of("DELAYED", "MANGLED_REF", "DATE_SHIFTED", "AGGREGATED")) {
            assertThat(new InjectedIssue(matchedAnyway, "p", "SALE", "").category()).isEmpty();
        }
    }
}
