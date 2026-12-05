package com.recon.ledger.web;

import com.recon.ledger.idempotency.IdempotencyService;
import com.recon.ledger.idempotency.IdempotentResult;
import com.recon.ledger.idempotency.StoredResponse;
import com.recon.ledger.service.LedgerService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Write endpoints. Each REQUIRES an Idempotency-Key header (missing → 400): in a ledger, a write that
 * can't be safely retried is a double-charge waiting to happen.
 * A replayed response carries the header {@code Idempotent-Replayed: true}.
 */
@RestController
public class EntryController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final LedgerService ledger;
    private final IdempotencyService idempotency;
    private final JsonMapper json;

    public EntryController(LedgerService ledger, IdempotencyService idempotency, JsonMapper json) {
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.json = json;
    }

    public record EntryCreated(long entryId) {
    }

    @PostMapping("/entries")
    public ResponseEntity<String> post(@RequestHeader(IDEMPOTENCY_KEY) String key, @RequestBody PostEntryRequest request) {
        // Hash the PARSED request re-serialized, not the raw bytes, so whitespace or key order
        // differences in a retry don't count as "a different request".
        String hash = IdempotencyService.sha256(json.writeValueAsString(request));
        IdempotentResult result = idempotency.execute("POST /entries", key, hash, () -> {
            long entryId = ledger.post(request.toDomain());
            return new StoredResponse(201, json.writeValueAsString(new EntryCreated(entryId)));
        });
        return toResponse(result);
    }

    @PostMapping("/entries/{entryId}/reversal")
    public ResponseEntity<String> reverse(
            @RequestHeader(IDEMPOTENCY_KEY) String key,
            @PathVariable long entryId,
            @RequestBody ReverseEntryRequest request) {
        if (request.reason() == null || request.reason().isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        String hash = IdempotencyService.sha256(entryId + "|" + json.writeValueAsString(request));
        IdempotentResult result = idempotency.execute("POST /entries/{id}/reversal", key, hash, () -> {
            long reversalId = ledger.reverse(entryId, request.reason());
            return new StoredResponse(201, json.writeValueAsString(new EntryCreated(reversalId)));
        });
        return toResponse(result);
    }

    private static ResponseEntity<String> toResponse(IdempotentResult result) {
        var builder = ResponseEntity.status(result.response().status()).contentType(MediaType.APPLICATION_JSON);
        if (result.replayed()) {
            builder.header("Idempotent-Replayed", "true");
        }
        return builder.body(result.response().body());
    }
}
