package com.recon.recon.adjustments;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** The four-eyes rule, as a plain unit test: no Spring, no database, no roles. */
class AdjustmentRuleTest {

    static final long MAKER = 7;

    static Adjustment withStatus(String status) {
        return new Adjustment(1, 10, AdjustmentType.WRITE_OFF, 50_000, "INR", "bank never paid", status,
                MAKER, null, null, null, Instant.now(), null, null);
    }

    @Test
    void someoneElseMayDecideAProposal() {
        assertThatCode(() -> withStatus("PROPOSED").checkCanBeDecidedBy(8)).doesNotThrowAnyException();
    }

    @Test
    void theMakerMayNotDecideTheirOwnProposal() {
        assertThatThrownBy(() -> withStatus("PROPOSED").checkCanBeDecidedBy(MAKER))
                .isInstanceOf(SelfApprovalException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPROVED", "REJECTED", "CANCELLED", "POSTED"})
    void onlyAProposalCanBeDecided(String status) {
        assertThatThrownBy(() -> withStatus(status).checkCanBeDecidedBy(8))
                .isInstanceOf(AdjustmentConflictException.class)
                .hasMessageContaining(status);
    }
}
