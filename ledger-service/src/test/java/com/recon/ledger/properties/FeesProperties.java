package com.recon.ledger.properties;

import static org.assertj.core.api.Assertions.assertThat;

import com.recon.ledger.domain.Fees;
import java.math.BigDecimal;
import java.math.RoundingMode;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;

/** Fees.percentOf agrees with BigDecimal (slow but obviously right) on every amount and rate. */
class FeesProperties {

    @Property(tries = 10_000)
    void matchesBigDecimalHalfUp(@ForAll @LongRange(min = 0, max = Long.MAX_VALUE / 10_000) long amount,
                                 @ForAll @IntRange(min = 0, max = 10_000) int bps) {
        long expected = BigDecimal.valueOf(amount)
                .multiply(BigDecimal.valueOf(bps))
                .divide(BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_UP)
                .longValueExact();

        assertThat(Fees.percentOf(amount, bps)).isEqualTo(expected);
    }
}
