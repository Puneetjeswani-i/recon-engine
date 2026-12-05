package com.recon.ledger.web;

import com.recon.ledger.service.LedgerService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Idempotency-Key handling for these write endpoints arrives in M2.
@RestController
public class EntryController {

    private final LedgerService ledger;

    public EntryController(LedgerService ledger) {
        this.ledger = ledger;
    }

    public record EntryCreated(long entryId) {
    }

    @PostMapping("/entries")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryCreated post(@RequestBody PostEntryRequest request) {
        return new EntryCreated(ledger.post(request.toDomain()));
    }

    @PostMapping("/entries/{entryId}/reversal")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryCreated reverse(@PathVariable long entryId, @RequestBody ReverseEntryRequest request) {
        if (request.reason() == null || request.reason().isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        return new EntryCreated(ledger.reverse(entryId, request.reason()));
    }
}
