package com.recon.simulator;

import com.recon.common.events.PaymentEvent;
import com.recon.common.events.Topics;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Sends {@code sim.count} events at {@code sim.rate} per second, keyed by paymentId, then returns. */
@Component
public class SimulatorRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SimulatorRunner.class);

    private final SimulatorProperties props;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json = JsonMapper.builder().build();

    public SimulatorRunner(SimulatorProperties props, KafkaTemplate<String, String> kafka) {
        this.props = props;
        this.kafka = kafka;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        var traffic = new TrafficGenerator(props, Clock.systemUTC());
        long nanosPerEvent = props.rate() > 0 ? (long) (1_000_000_000L / props.rate()) : 0;
        Map<String, Integer> byType = new HashMap<>();
        long start = System.nanoTime();

        for (int i = 1; i <= props.count(); i++) {
            PaymentEvent event = traffic.next();
            kafka.send(Topics.PAYMENTS, event.paymentId(), json.writeValueAsString(event));
            byType.merge(event.getClass().getSimpleName(), 1, Integer::sum);

            if (i % 100 == 0 || i == props.count()) {
                log.info("sent {}/{} {}", i, props.count(), byType);
            }
            long due = start + i * nanosPerEvent;   // pace against the start, so small delays don't add up
            long wait = due - System.nanoTime();
            if (wait > 0) {
                Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
            }
        }
        kafka.flush();   // don't exit before every message is really in Kafka
        log.info("done: {} messages in {} ms", props.count(), (System.nanoTime() - start) / 1_000_000);
    }
}
