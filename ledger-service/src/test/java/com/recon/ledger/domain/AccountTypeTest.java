package com.recon.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Balances from the ₹1000 payment walkthrough: capture, fee 2000, GST 360, payout 97640 (all paise). */
class AccountTypeTest {

    @Test
    void assetBalanceIsDebitsMinusCredits() {
        // bank: +100000 in from the capture, -97640 out in the payout
        assertThat(AccountType.ASSET.balance(100_000, 97_640)).isEqualTo(2_360);
    }

    @Test
    void liabilityBalanceIsCreditsMinusDebits() {
        // merchant_payable: credited 100000, then debited 2000 + 360 + 97640 → fully paid out
        assertThat(AccountType.LIABILITY.balance(2_000 + 360 + 97_640, 100_000)).isZero();
        // gst_payable: credited 360, never debited → we owe ₹3.60
        assertThat(AccountType.LIABILITY.balance(0, 360)).isEqualTo(360);
    }

    @Test
    void revenueBalanceIsCreditsMinusDebits() {
        assertThat(AccountType.REVENUE.balance(0, 2_000)).isEqualTo(2_000);
    }

    @Test
    void expenseGrowsOnTheDebitSideLikeAnAsset() {
        assertThat(AccountType.EXPENSE.normalBalance()).isEqualTo(Direction.DEBIT);
        assertThat(AccountType.EXPENSE.balance(30, 0)).isEqualTo(30);
    }

    @Test
    void neverSilentlyWraps() {
        assertThatThrownBy(() -> AccountType.ASSET.balance(Long.MIN_VALUE, 1))
                .isInstanceOf(ArithmeticException.class);
    }
}
