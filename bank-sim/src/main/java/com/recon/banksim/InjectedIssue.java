package com.recon.banksim;

/**
 * Something the generator did on purpose, written to the truth file so recon (M6) can be checked against it.
 *
 * @param kind   MISSING (row left out), DUPLICATE (row sent twice), DELAYED (settled later than T+1),
 *               MANGLED_REF (bank's own reference instead of ours), DATE_SHIFTED (txn_date one day later),
 *               AGGREGATED (reported inside one merchant line, not on its own)
 */
public record InjectedIssue(String kind, String paymentId, String type, String detail) {
}
