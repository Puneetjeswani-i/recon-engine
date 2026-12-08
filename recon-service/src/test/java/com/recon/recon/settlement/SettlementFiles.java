package com.recon.recon.settlement;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Builds HDFC-format files for tests. */
final class SettlementFiles {

    static final DateTimeFormatter D = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    static final DateTimeFormatter REF = DateTimeFormatter.ofPattern("yyMMdd");

    private SettlementFiles() {
    }

    /** n valid lines with unique payment ids; amounts follow the bank's rules (0.40% fee, 18% GST, truncated). */
    static List<String> validLines(int n, long seed) {
        var random = new Random(seed);
        List<String> lines = new ArrayList<>(n);
        LocalDate txn = LocalDate.of(2026, 12, 8);
        for (int i = 0; i < n; i++) {
            long gross = 1 + random.nextInt(5_000_000);
            long fee = gross * 40 / 10_000;
            long gst = fee * 18 / 100;
            String utr = "HDFCN261209%07d".formatted(1 + i / 500);
            String ref = "HDFC/" + txn.format(REF) + "/%016X".formatted(random.nextLong());
            lines.add(String.join(",", txn.plusDays(1).format(D), utr, ref, txn.format(D), "SALE",
                    rupees(gross), rupees(fee), rupees(gst), rupees(gross - fee - gst)));
        }
        return lines;
    }

    static String rupees(long paise) {
        return "%d.%02d".formatted(paise / 100, paise % 100);
    }

    static Path write(Path dir, String name, List<String> lines) throws IOException {
        Path file = dir.resolve(name);
        List<String> all = new ArrayList<>(lines.size() + 1);
        all.add(HdfcLineParser.HEADER);
        all.addAll(lines);
        Files.write(file, all);
        return file;
    }
}
