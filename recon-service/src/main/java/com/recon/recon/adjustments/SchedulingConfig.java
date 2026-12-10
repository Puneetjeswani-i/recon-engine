package com.recon.recon.adjustments;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on the retry of unposted adjustments. Tests switch it off and call the poster themselves. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "recon.adjustments.retry-enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {
}
