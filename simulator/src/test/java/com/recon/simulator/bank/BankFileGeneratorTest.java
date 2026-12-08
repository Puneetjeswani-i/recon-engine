package com.recon.simulator.bank;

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

    static final MessConfig MESS = new MessConfig(0.01, 0.005, 0.02, 500, 42);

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
}
