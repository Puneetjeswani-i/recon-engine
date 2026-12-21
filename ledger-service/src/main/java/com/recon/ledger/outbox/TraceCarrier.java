package com.recon.ledger.outbox;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import java.util.HashMap;
import java.util.Map;

/**
 * Carries a trace across the outbox: {@link #current()} turns "the trace we're in now" into a string to store,
 * {@link #resume(String)} makes that trace current again later, on another thread. Same W3C format as the
 * {@code traceparent} HTTP and Kafka header.
 */
final class TraceCarrier {

    private static final W3CTraceContextPropagator W3C = W3CTraceContextPropagator.getInstance();

    private static final TextMapGetter<Map<String, String>> FROM_MAP = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private TraceCarrier() {
    }

    /** the current trace as "00-traceid-spanid-01", or null when there is no trace */
    static String current() {
        Map<String, String> headers = new HashMap<>();
        W3C.inject(Context.current(), headers, Map::put);
        return headers.get("traceparent");
    }

    /** make the stored trace current until the scope is closed; with null, nothing changes */
    static Scope resume(String traceparent) {
        if (traceparent == null) {
            return Scope.noop();
        }
        return W3C.extract(Context.root(), Map.of("traceparent", traceparent), FROM_MAP).makeCurrent();
    }
}
