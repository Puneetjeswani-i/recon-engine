package com.recon.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import org.junit.jupiter.api.Test;

/** The outbox keeps a request's trace so the poller, later and on another thread, can carry it on. */
class TraceCarrierTest {

    static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String SPAN = "00f067aa0ba902b7";

    @Test
    void savesTheCurrentTraceInW3cFormat() {
        var request = SpanContext.create(TRACE, SPAN, TraceFlags.getSampled(), TraceState.getDefault());
        try (var ignored = Context.root().with(Span.wrap(request)).makeCurrent()) {
            assertThat(TraceCarrier.current()).isEqualTo("00-" + TRACE + "-" + SPAN + "-01");
        }
    }

    @Test
    void outsideAnyTraceThereIsNothingToSave() {
        assertThat(TraceCarrier.current()).isNull();
    }

    @Test
    void resumingMakesTheSavedTraceCurrentAgainAndClosingEndsIt() {
        try (var ignored = TraceCarrier.resume("00-" + TRACE + "-" + SPAN + "-01")) {
            SpanContext now = Span.current().getSpanContext();
            assertThat(now.getTraceId()).isEqualTo(TRACE);
            assertThat(now.getSpanId()).isEqualTo(SPAN);
            assertThat(now.isRemote()).isTrue();          // a parent from elsewhere: new spans become its children
        }
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    @Test
    void aRowWithoutATraceChangesNothing() {
        try (var ignored = TraceCarrier.resume(null)) {
            assertThat(Span.current().getSpanContext().isValid()).isFalse();
        }
    }
}
