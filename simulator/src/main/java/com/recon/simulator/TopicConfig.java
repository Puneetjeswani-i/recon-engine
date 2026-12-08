package com.recon.simulator;

import com.recon.common.events.Topics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Creates the payments topic if the ledger hasn't yet (auto-create is off in docker-compose).
 * Same partition count as the ledger, from {@link Topics#PARTITIONS}. If it already exists, nothing changes.
 */
@Configuration
class TopicConfig {

    @Bean
    NewTopic paymentsTopic() {
        return TopicBuilder.name(Topics.PAYMENTS).partitions(Topics.PARTITIONS).replicas(1).build();
    }
}
