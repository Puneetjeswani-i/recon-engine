package com.recon.recon.ledger;

import com.recon.common.events.EntryPosted;
import com.recon.common.events.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Reads the ledger's {@link EntryPosted} events (from its outbox) into recon's ledger_txns. */
@Component
@ConditionalOnProperty(name = "recon.kafka.enabled", havingValue = "true")
public class LedgerEntriesListener {

    private static final Logger log = LoggerFactory.getLogger(LedgerEntriesListener.class);

    /** Ignores unknown fields: the ledger may add some without breaking recon. */
    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final LedgerEntryHandler handler;

    public LedgerEntriesListener(LedgerEntryHandler handler) {
        this.handler = handler;
    }

    @KafkaListener(topics = Topics.LEDGER_ENTRIES)
    public void on(String value) {
        EntryPosted event = json.readValue(value, EntryPosted.class);
        var outcome = handler.handle(event);
        log.debug("entry {} ({}): {}", event.entryId(), event.reference(), outcome);
    }
}
