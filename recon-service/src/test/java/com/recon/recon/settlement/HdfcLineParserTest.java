package com.recon.recon.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HdfcLineParserTest {

    static final String GOOD = "09-12-2026,HDFCN2612090000001,HDFC/261208/3F2A9C-01,08-12-2026,SALE,1234.50,4.93,0.88,1228.69";

    @Test
    void parsesAndNormalizesAGoodLine() {
        SettlementLine l = HdfcLineParser.parse(7, new RawLine(2, GOOD));

        assertThat(l.fileId()).isEqualTo(7);
        assertThat(l.lineNumber()).isEqualTo(2);
        assertThat(l.raw()).isEqualTo(GOOD);                         // untouched
        assertThat(l.settlementDate()).isEqualTo(LocalDate.of(2026, 12, 9));
        assertThat(l.txnDate()).isEqualTo(LocalDate.of(2026, 12, 8));
        assertThat(l.utr()).isEqualTo("HDFCN2612090000001");
        assertThat(l.bankRef()).isEqualTo("HDFC/261208/3F2A9C-01");
        assertThat(l.paymentId()).isEqualTo("pay_3f2a9c-01");      // back to our format
        assertThat(l.type()).isEqualTo("SALE");
        assertThat(l.gross()).isEqualTo(123_450);
        assertThat(l.fee()).isEqualTo(493);
        assertThat(l.gst()).isEqualTo(88);
        assertThat(l.net()).isEqualTo(122_869);
    }

    @Test
    void smallAmountsAreExact() {
        var l = HdfcLineParser.parse(1, new RawLine(2,
                "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,REFUND,0.05,0.00,0.00,0.05"));
        assertThat(l.gross()).isEqualTo(5);
        assertThat(l.net()).isEqualTo(5);
    }

    @Test
    void anAggregatedLineCarriesTheMerchantInsteadOfAPayment() {
        var l = HdfcLineParser.parse(1, new RawLine(2,
                "09-12-2026,HDFCN2612090000001,HDFC/MID/M_PREMIUM,08-12-2026,SALE,4000.00,16.00,2.88,3981.12"));

        assertThat(l.merchantId()).isEqualTo("m_premium");
        assertThat(l.paymentId()).isNull();
        assertThat(l.gross()).isEqualTo(400_000);
    }

    @Test
    void anItemizedLineHasNoMerchant() {
        assertThat(HdfcLineParser.parse(7, new RawLine(2, GOOD)).merchantId()).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"HDFCREF000123456", "ICICI/261208/AB", "HDFC/261208/ab", "HDFC/2612/3F2A"})
    void aReferenceThatIsNotOursIsKeptWithoutAPaymentId(String bankRef) {
        var l = HdfcLineParser.parse(1, new RawLine(2,
                "09-12-2026,HDFCN2612090000001," + bankRef + ",08-12-2026,SALE,1.00,0.00,0.00,1.00"));

        assertThat(l.paymentId()).isNull();             // imported, not rejected: the money is real
        assertThat(l.bankRef()).isEqualTo(bankRef);     // what the bank wrote, for a human
        assertThat(l.gross()).isEqualTo(100);
    }

    @ParameterizedTest(name = "{1}")
    @CsvSource(delimiter = '|', value = {
            "''                                                                                             | empty line",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,1.00,0.00,0.00                    | expected 9 columns",
            "31-02-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,1.00,0.00,0.00,1.00               | bad settlement_date",
            "2026-12-09,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,1.00,0.00,0.00,1.00               | bad settlement_date",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,8-12-2026,SALE,1.00,0.00,0.00,1.00                | bad txn_date",
            "09-12-2026,12345,HDFC/261208/AB,08-12-2026,SALE,1.00,0.00,0.00,1.00                            | bad utr",
            "09-12-2026,HDFCN2612090000001,,08-12-2026,SALE,1.00,0.00,0.00,1.00                             | empty bank_ref",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,PAYOUT,1.00,0.00,0.00,1.00             | unknown type",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,12.3x,0.00,0.00,1.00              | bad gross",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,1.5,0.00,0.00,1.50                | bad gross",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,-1.00,0.00,0.00,-1.00             | bad gross",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,\"1,234.50\",0.00,0.00,1234.50     | expected 9 columns",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,0.00,0.00,0.00,0.00               | gross is 0",
            "09-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,100.00,0.40,0.07,99.54            | != gross - fee - gst",
            "07-12-2026,HDFCN2612090000001,HDFC/261208/AB,08-12-2026,SALE,1.00,0.00,0.00,1.00               | before the transaction",
    })
    void rejectsWithAReason(String line, String reason) {
        assertThatThrownBy(() -> HdfcLineParser.parse(1, new RawLine(5, line)))
                .isInstanceOf(InvalidLineException.class)
                .hasMessageContaining(reason);
    }
}
