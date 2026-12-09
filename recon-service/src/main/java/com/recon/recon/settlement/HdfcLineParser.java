package com.recon.recon.settlement;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses and normalizes one line of an HDFC settlement file:
 * <pre>settlement_date,utr,bank_ref,txn_date,type,gross,fee,gst,net
 * 09-12-2026,HDFCN2612090000001,HDFC/261208/3F2A9C,08-12-2026,SALE,1234.50,4.93,0.88,1228.69</pre>
 * Throws {@link InvalidLineException} with a human-readable reason for anything it can't trust.
 * A bank_ref that isn't ours ({@code HDFC/yyMMdd/<id>}) is imported with a null paymentId, not rejected.
 */
public final class HdfcLineParser {

    public static final String HEADER = "settlement_date,utr,bank_ref,txn_date,type,gross,fee,gst,net";

    /** STRICT + uuuu: "31-02-2026" is an error, not silently March 3rd. */
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-uuuu").withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern AMOUNT = Pattern.compile("\\d{1,15}\\.\\d{2}");
    private static final Pattern BANK_REF = Pattern.compile("HDFC/\\d{6}/([0-9A-F-]+)");
    private static final Pattern MERCHANT_REF = Pattern.compile("HDFC/MID/([A-Z0-9_]+)");
    private static final Pattern UTR = Pattern.compile("[A-Z]{4}N\\d{13}");
    private static final Set<String> TYPES = Set.of("SALE", "REFUND", "CHARGEBACK");

    private HdfcLineParser() {
    }

    public static SettlementLine parse(long fileId, RawLine line) {
        String text = line.text();
        if (text == null || text.isBlank()) {
            throw new InvalidLineException("empty line");
        }
        String[] f = text.split(",", -1);
        if (f.length != 9) {
            throw new InvalidLineException("expected 9 columns, found " + f.length);
        }
        LocalDate settlementDate = date(f[0], "settlement_date");
        String utr = f[1].trim();
        if (!UTR.matcher(utr).matches()) {
            throw new InvalidLineException("bad utr '" + utr + "'");
        }
        String bankRef = f[2].trim();
        if (bankRef.isEmpty()) {
            throw new InvalidLineException("empty bank_ref");
        }
        // A reference we can't decode is NOT a reason to reject: the money is real. payment_id stays null and
        // the fuzzy rules (M7) try amount + date instead.
        var ref = BANK_REF.matcher(bankRef);
        String paymentId = ref.matches() ? normalizePaymentId(ref.group(1)) : null;
        // An aggregated line: one line for many payments of one merchant (rule 3 matches it).
        var mid = MERCHANT_REF.matcher(bankRef);
        String merchantId = mid.matches() ? mid.group(1).toLowerCase() : null;
        LocalDate txnDate = date(f[3], "txn_date");
        String type = f[4].trim();
        if (!TYPES.contains(type)) {
            throw new InvalidLineException("unknown type '" + type + "'");
        }
        long gross = paise(f[5], "gross");
        long fee = paise(f[6], "fee");
        long gst = paise(f[7], "gst");
        long net = paise(f[8], "net");
        if (gross == 0) {
            throw new InvalidLineException("gross is 0");
        }
        if (net != gross - fee - gst) {
            throw new InvalidLineException("net " + f[8] + " != gross - fee - gst");
        }
        if (settlementDate.isBefore(txnDate)) {
            throw new InvalidLineException("settled " + settlementDate + " before the transaction " + txnDate);
        }
        return new SettlementLine(fileId, line.lineNumber(), text, settlementDate, utr, bankRef,
                paymentId, merchantId, txnDate, type, gross, fee, gst, net);
    }

    /** The bank's {@code 3F2A9C-...} back to our {@code pay_3f2a9c-...}. */
    static String normalizePaymentId(String bankPart) {
        return "pay_" + bankPart.toLowerCase();
    }

    private static LocalDate date(String value, String column) {
        try {
            return LocalDate.parse(value.trim(), DATE);
        } catch (DateTimeParseException e) {
            throw new InvalidLineException("bad " + column + " '" + value + "'");
        }
    }

    /** "1234.50" → 123450. No floating point: the digits are joined as text. */
    private static long paise(String value, String column) {
        String v = value.trim();
        if (!AMOUNT.matcher(v).matches()) {
            throw new InvalidLineException("bad " + column + " '" + value + "'");
        }
        return Long.parseLong(v.replace(".", ""));
    }
}
