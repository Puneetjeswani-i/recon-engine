package com.recon.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class PaymentEventJsonTest {

    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant AT = Instant.parse("2026-12-08T10:15:30Z");

    @Test
    void everyEventTypeSurvivesAJsonRoundTrip() {
        List<PaymentEvent> events = List.of(
                new PaymentCaptured(ID, 1, AT, "pay_42", "m_7", 100_000, "INR"),
                new RefundProcessed(ID, 1, AT, "pay_42", "m_7", 40_000, "INR"),
                new ChargebackRaised(ID, 1, AT, "pay_42", "m_7", 100_000, "INR"));

        for (PaymentEvent event : events) {
            String text = json.writeValueAsString(event);
            assertThat(json.readValue(text, PaymentEvent.class)).isEqualTo(event);
        }
    }

    @Test
    void wireFormatNamesTheTypeAndUsesReadableTimes() {
        String text = json.writeValueAsString(new PaymentCaptured(ID, 1, AT, "pay_42", "m_7", 100_000, "INR"));

        assertThat(text)
                .contains("\"type\":\"PaymentCaptured\"")
                .contains("\"occurredAt\":\"2026-12-08T10:15:30Z\"")
                .contains("\"amount\":100000");
    }

    @Test
    void consumerIgnoresFieldsAddedByANewerProducer() {
        String fromTheFuture = """
                {"type":"PaymentCaptured","eventId":"%s","version":1,"occurredAt":"2026-12-08T10:15:30Z",
                 "paymentId":"pay_42","merchantId":"m_7","amount":100000,"currency":"INR","cardNetwork":"VISA"}"""
                .formatted(ID);

        assertThat(json.readValue(fromTheFuture, PaymentEvent.class)).isInstanceOf(PaymentCaptured.class);
    }

    @Test
    void unknownEventTypeIsRejected() {
        String text = """
                {"type":"PaymentTeleported","eventId":"%s","version":1,"occurredAt":"2026-12-08T10:15:30Z",
                 "paymentId":"pay_42","merchantId":"m_7","amount":1,"currency":"INR"}""".formatted(ID);

        assertThatThrownBy(() -> json.readValue(text, PaymentEvent.class)).hasMessageContaining("PaymentTeleported");
    }

    @Test
    void malformedEventsAreRejectedWhenBuilt() {
        assertThatThrownBy(() -> new PaymentCaptured(ID, 1, AT, "pay_42", "m_7", 0, "INR"))
                .hasMessageContaining("amount");
        assertThatThrownBy(() -> new PaymentCaptured(ID, 1, AT, "pay_42", "m_7", -5, "INR"))
                .hasMessageContaining("amount");
        assertThatThrownBy(() -> new PaymentCaptured(ID, 0, AT, "pay_42", "m_7", 1, "INR"))
                .hasMessageContaining("version");
        assertThatThrownBy(() -> new PaymentCaptured(ID, 1, AT, " ", "m_7", 1, "INR"))
                .hasMessageContaining("paymentId");
        assertThatThrownBy(() -> new PaymentCaptured(ID, 1, AT, "pay_42", "", 1, "INR"))
                .hasMessageContaining("merchantId");
        assertThatThrownBy(() -> new PaymentCaptured(ID, 1, AT, "pay_42", "m_7", 1, "inr"))
                .hasMessageContaining("currency");
        assertThatThrownBy(() -> new PaymentCaptured(null, 1, AT, "pay_42", "m_7", 1, "INR"))
                .hasMessageContaining("eventId");
        assertThatThrownBy(() -> new PaymentCaptured(ID, 1, null, "pay_42", "m_7", 1, "INR"))
                .hasMessageContaining("occurredAt");
    }

    @Test
    void malformedEventsAreRejectedWhenParsed() {
        String negative = """
                {"type":"RefundProcessed","eventId":"%s","version":1,"occurredAt":"2026-12-08T10:15:30Z",
                 "paymentId":"pay_42","merchantId":"m_7","amount":-100,"currency":"INR"}""".formatted(ID);

        assertThatThrownBy(() -> json.readValue(negative, PaymentEvent.class)).hasStackTraceContaining("amount must be positive");
    }
}
