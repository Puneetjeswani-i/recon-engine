package com.recon.ledger.events;

/** A merchant's fee rate (MDR) and the GST rate charged on that fee, in basis points. */
public record MerchantPricing(String merchantId, int feeBps, int gstBps) {
}
