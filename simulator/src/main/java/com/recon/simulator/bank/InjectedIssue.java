package com.recon.simulator.bank;

/**
 * Something the generator did on purpose, written to the truth file so recon (M6) can be checked against it.
 *
 * @param kind   MISSING (row left out), DUPLICATE (row sent twice), DELAYED (settled later than T+1)
 */
public record InjectedIssue(String kind, String paymentId, String type, String detail) {
}
