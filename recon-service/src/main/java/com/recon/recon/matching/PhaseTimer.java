package com.recon.recon.matching;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** A stopwatch with laps: each {@link #lap(String)} records the time since the previous lap, under that name. */
final class PhaseTimer {

    private final Map<String, Duration> laps = new LinkedHashMap<>();
    private long last = System.nanoTime();

    void lap(String phase) {
        long now = System.nanoTime();
        laps.merge(phase, Duration.ofNanos(now - last), Duration::plus);
        last = now;
    }

    Map<String, Duration> laps() {
        return laps;
    }

    /** "load_internal=120 load_bank=95 ..." in milliseconds, in the order the phases ran */
    String summaryMs() {
        return laps.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().toMillis())
                .collect(Collectors.joining(" "));
    }
}
