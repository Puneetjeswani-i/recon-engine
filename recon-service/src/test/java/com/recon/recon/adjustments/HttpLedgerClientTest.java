package com.recon.recon.adjustments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** What recon sends the ledger: balanced lines on the type's accounts, and the adjustment's Idempotency-Key. */
class HttpLedgerClientTest {

    static Adjustment approved(long id, AdjustmentType type, long amount) {
        return new Adjustment(id, 10, type, amount, "INR", "bank never paid", "APPROVED", 7, 8L, null, null,
                Instant.now(), Instant.now(), null);
    }

    @Test
    void postsABalancedEntryWithTheAdjustmentsIdempotencyKey() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new HttpLedgerClient(builder, "http://ledger");

        server.expect(requestTo("http://ledger/accounts?code=recon_write_off")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":11,\"code\":\"recon_write_off\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ledger/accounts?code=bank_settlement_clearing"))
                .andRespond(withSuccess("{\"id\":1,\"code\":\"bank_settlement_clearing\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://ledger/entries")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "adjustment-42"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.reference").value("adjustment:42"))
                .andExpect(jsonPath("$.postings[0].accountId").value(11))
                .andExpect(jsonPath("$.postings[0].direction").value("DEBIT"))
                .andExpect(jsonPath("$.postings[0].amount").value(50_000))
                .andExpect(jsonPath("$.postings[1].accountId").value(1))
                .andExpect(jsonPath("$.postings[1].direction").value("CREDIT"))
                .andExpect(jsonPath("$.postings[1].amount").value(50_000))
                .andRespond(withSuccess("{\"entryId\":990}", MediaType.APPLICATION_JSON));
        // a second write-off: the account ids are already known, only the entry is sent
        server.expect(requestTo("http://ledger/entries")).andExpect(header("Idempotency-Key", "adjustment-43"))
                .andRespond(withSuccess("{\"entryId\":991}", MediaType.APPLICATION_JSON));

        assertThat(client.post(approved(42, AdjustmentType.WRITE_OFF, 50_000))).isEqualTo(990);
        assertThat(client.post(approved(43, AdjustmentType.WRITE_OFF, 1_000))).isEqualTo(991);
        server.verify();
    }
}
