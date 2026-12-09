package com.recon.simulator.bank;

import com.recon.banksim.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.LocalDate;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a bank settlement file for what the ledger posted in a date range, plus a truth file.
 *
 * <pre>
 * ./mvnw -pl simulator -am spring-boot:run \
 *   -Dspring-boot.run.main-class=com.recon.simulator.bank.BankFileCli \
 *   -Dspring-boot.run.arguments="2026-12-08 2026-12-08 target/hdfc-settlement.csv 42 m_premium"
 * </pre>
 * The optional 5th argument: merchants (comma-separated) the bank pays in aggregated lines.
 * Reads the ledger at {@code LEDGER_DB_URL} (default: the docker-compose database).
 * Writes {@code <out>} and {@code <out>.truth.json} (what was made missing, duplicated or delayed).
 */
public final class BankFileCli {

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: BankFileCli <from yyyy-MM-dd> <to yyyy-MM-dd> <out.csv> [seed] [aggregated,merchants]");
            System.exit(2);
        }
        LocalDate from = LocalDate.parse(args[0]);
        LocalDate to = LocalDate.parse(args[1]);
        Path out = Path.of(args[2]);
        long seed = args.length > 3 ? Long.parseLong(args[3]) : System.nanoTime();

        String url = System.getenv().getOrDefault("LEDGER_DB_URL", "jdbc:postgresql://localhost:5432/ledger");
        String user = System.getenv().getOrDefault("LEDGER_DB_USER", "ledger");
        String password = System.getenv().getOrDefault("LEDGER_DB_PASSWORD", "ledger");

        try (var db = DriverManager.getConnection(url, user, password)) {
            var txns = LedgerTxnReader.read(db, from, to);
            var mess = MessConfig.realistic(seed);
            if (args.length > 4) {
                mess = mess.aggregating(args[4].split(","));
            }
            var result = BankFileGenerator.generate(txns, mess);
            if (out.getParent() != null) {
                Files.createDirectories(out.getParent());
            }
            Files.writeString(out, BankCsv.write(result.rows()));
            var json = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
            Files.writeString(Path.of(out + ".truth.json"), json.writeValueAsString(result.issues()));
            System.out.printf("%d ledger txns → %d rows in %s, %d injected issues (seed %d)%n",
                    txns.size(), result.rows().size(), out, result.issues().size(), seed);
        }
    }
}
