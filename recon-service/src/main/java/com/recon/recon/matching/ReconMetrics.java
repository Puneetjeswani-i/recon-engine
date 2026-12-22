package com.recon.recon.matching;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Business metrics: "is the money OK?". Spring measures HTTP and the JVM by itself; only we know what a recon
 * run, a match rate or an open break is.
 * <pre>
 *   recon.run.duration       Timer    how long each run took (count, total, max)
 *   recon.results{outcome}   Counter  results produced, by outcome (MATCHED, DUPLICATE, UNMATCHED_*)
 *   recon.match.rate         Gauge    the last run's match rate, 0..1
 *   recon.breaks.open        Gauge    open breaks right now (asked from the database at each export)
 * </pre>
 */
@Component
public class ReconMetrics {

    private final MeterRegistry registry;
    private final Timer runDuration;
    private final AtomicReference<Double> lastMatchRate = new AtomicReference<>(Double.NaN);   // NaN = no run yet

    public ReconMetrics(MeterRegistry registry, JdbcClient jdbc) {
        this.registry = registry;
        this.runDuration = Timer.builder("recon.run.duration").description("time to run recon over a period")
                .register(registry);
        // ✍️ 2: a reading taken whenever the metric is exported; the registry keeps the AtomicReference and reads it
        registry.gauge("recon.match.rate", lastMatchRate, AtomicReference::get);
        Gauge.builder("recon.breaks.open", () -> jdbc.sql(
                        "SELECT count(*) FROM breaks WHERE status IN ('OPEN', 'IN_PROGRESS', 'PENDING_APPROVAL')")
                        .query(Long.class).single())
                .description("breaks that still need a person").register(registry);
    }

    /** ✍️ 1: start the stopwatch; the run calls stop(sample) at the end */
    public Timer.Sample start() {
        return Timer.start(registry);
    }

    public void stop(Timer.Sample sample) {
        sample.stop(runDuration);
    }

    /** M12: one timer per phase of a run (recon.run.phase{phase=load_internal,...}) */
    public void phases(java.util.Map<String, java.time.Duration> laps) {
        laps.forEach((phase, d) -> Timer.builder("recon.run.phase").tag("phase", phase).register(registry).record(d));
    }

    public void runFinished(long internalInPeriod, long matched, java.util.Map<String, Long> byOutcome) {
        lastMatchRate.set(internalInPeriod == 0 ? Double.NaN : (double) matched / internalInPeriod);
        // ✍️ 3: add this run's count to the outcome's running total
        byOutcome.forEach((outcome, n) -> Counter.builder("recon.results").tag("outcome", outcome)
                .register(registry).increment(n));
    }
}
