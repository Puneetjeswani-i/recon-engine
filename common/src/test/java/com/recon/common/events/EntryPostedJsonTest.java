package com.recon.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class EntryPostedJsonTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private static final List<EntryPosted.Line> LINES = List.of(
            new EntryPosted.Line("bank_settlement_clearing", "DEBIT", 100_000, "INR"),
            new EntryPosted.Line("merchant_payable:m_7:INR", "CREDIT", 100_000, "INR"));

    @Test
    void survivesAJsonRoundTrip() {
        var event = new EntryPosted(UUID.randomUUID(), 1, Instant.parse("2026-12-08T10:15:30Z"), 42,
                "Payment captured pay_42", "capture:pay_42", null, LINES);

        assertThat(json.readValue(json.writeValueAsString(event), EntryPosted.class)).isEqualTo(event);
    }

    @Test
    void anEntryHasAtLeastTwoPostings() {
        assertThatThrownBy(() -> new EntryPosted(UUID.randomUUID(), 1, Instant.now(), 1, "x", null, null, LINES.subList(0, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
