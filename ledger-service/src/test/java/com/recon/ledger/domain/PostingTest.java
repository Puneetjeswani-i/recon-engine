package com.recon.ledger.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PostingTest {

    @Test
    void rejectsZeroAndNegativeAmounts() {
        assertThatThrownBy(() -> Posting.debit(1, 0, "INR")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Posting.credit(1, -100, "INR")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBadCurrencyCodes() {
        assertThatThrownBy(() -> Posting.debit(1, 100, "inr")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Posting.debit(1, 100, "RUPEES")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Posting.debit(1, 100, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsMissingDirectionAndBadAccount() {
        assertThatThrownBy(() -> new Posting(1, null, 100, "INR")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Posting.debit(0, 100, "INR")).isInstanceOf(IllegalArgumentException.class);
    }
}
