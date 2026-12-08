package com.recon.simulator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Publishes payment events to Kafka and exits.
 *
 * <pre>./mvnw -pl simulator -am spring-boot:run -Dspring-boot.run.arguments="--sim.count=1000 --sim.rate=50"</pre>
 */
@SpringBootApplication
@EnableConfigurationProperties(SimulatorProperties.class)
public class SimulatorApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(SimulatorApplication.class, args)));
    }
}
