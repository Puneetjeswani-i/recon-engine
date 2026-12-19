package com.recon.recon.classify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.recon.recon.matching.ReconRunService;
import com.recon.recon.security.Auth;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** GET /breaks/{id}/suggestion: picks the classifier, sends the facts with the answer, and fails politely. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SuggestionControllerTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static final java.util.concurrent.atomic.AtomicLong ENTRY_IDS = new java.util.concurrent.atomic.AtomicLong(1);
    static final LocalDate DAY = LocalDate.of(2033, 3, 3);

    @Autowired MockMvcTester mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ReconRunService runs;

    /** the real model is slow and not in CI: a stand-in we control */
    @MockitoBean AiClassifier ai;

    long breakId;

    @BeforeEach
    void oneUnpaidSale() {
        String pay = "pay_" + UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO ledger_txns (entry_id, event_id, payment_id, kind, amount, currency, txn_date)
                        VALUES (:id, :ev, :p, 'CAPTURE', 50000, 'INR', :d)""")
                .param("id", ENTRY_IDS.getAndIncrement()).param("ev", UUID.randomUUID()).param("p", pay).param("d", DAY).update();
        runs.run(DAY, DAY);
        breakId = jdbc.sql("SELECT id FROM breaks WHERE payment_id = :p").param("p", pay).query(Long.class).single();
        when(ai.name()).thenReturn("test-model");
    }

    @Test
    void rulesAnswerWithTheFactsTheyUsed() {
        assertThat(mvc.get().with(Auth.maker()).uri("/breaks/{id}/suggestion?by=rules", breakId))
                .hasStatusOk().bodyJson()
                .hasPathSatisfying("$.by", v -> v.assertThat().isEqualTo("rules"))
                .hasPathSatisfying("$.category", v -> v.assertThat().isEqualTo("UNKNOWN"))
                .hasPathSatisfying("$.facts", v -> v.assertThat().asString().contains("not matched to any bank line"));
    }

    @Test
    void aiIsTheDefault() {
        when(ai.classify(any())).thenReturn(new Suggestion(BreakCategory.TIMING, 0.9, "posted late"));
        assertThat(mvc.get().with(Auth.maker()).uri("/breaks/{id}/suggestion", breakId))
                .hasStatusOk().bodyJson()
                .hasPathSatisfying("$.by", v -> v.assertThat().isEqualTo("test-model"))
                .hasPathSatisfying("$.category", v -> v.assertThat().isEqualTo("TIMING"));
    }

    @Test
    void modelDownIs503AndPointsToTheRules() {
        when(ai.classify(any())).thenThrow(new IllegalStateException("connection refused"));
        assertThat(mvc.get().with(Auth.maker()).uri("/breaks/{id}/suggestion?by=ai", breakId))
                .hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void unknownBreakIs404AndUnknownClassifierIs400() {
        assertThat(mvc.get().with(Auth.maker()).uri("/breaks/{id}/suggestion?by=rules", 987_654_321L))
                .hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().with(Auth.maker()).uri("/breaks/{id}/suggestion?by=astrology", breakId))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }
}
