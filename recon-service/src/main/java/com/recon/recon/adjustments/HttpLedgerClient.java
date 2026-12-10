package com.recon.recon.adjustments;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Talks to ledger-service over HTTP. {@code Idempotency-Key: adjustment-<id>}: a retry after a timeout (did it
 * post or not?) can never post twice; the ledger answers with the entry it already made.
 */
@Component
public class HttpLedgerClient implements LedgerClient {

    private final RestClient http;
    private final Map<String, Long> accountIds = new ConcurrentHashMap<>();

    public HttpLedgerClient(RestClient.Builder builder, @Value("${recon.ledger.base-url}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    record Line(long accountId, String direction, long amount, String currency) {
    }

    record EntryRequest(String description, String reference, List<Line> postings) {
    }

    record EntryCreated(long entryId) {
    }

    record AccountResponse(long id, String code) {
    }

    @Override
    public long post(Adjustment a) {
        var body = new EntryRequest(
                "Recon adjustment " + a.id() + " (" + a.type() + ", break " + a.breakId() + "): " + a.reason(),
                "adjustment:" + a.id(),
                List.of(new Line(accountId(a.type().debitAccount), "DEBIT", a.amount(), a.currency()),
                        new Line(accountId(a.type().creditAccount), "CREDIT", a.amount(), a.currency())));
        EntryCreated created = http.post().uri("/entries")
                .header("Idempotency-Key", "adjustment-" + a.id())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(EntryCreated.class);
        return created.entryId();
    }

    /** Account codes never change their id, so ask once. */
    long accountId(String code) {
        return accountIds.computeIfAbsent(code, c -> http.get().uri("/accounts?code={code}", c)
                .retrieve().body(AccountResponse.class).id());
    }
}
