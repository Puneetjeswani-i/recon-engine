-- M4: the ledger owns the money rules. Each merchant's fee rate (MDR) and the GST rate on that fee,
-- in basis points (1 bp = 0.01%, so 175 bp = 1.75%). Rates are whole numbers: no floating point anywhere.
CREATE TABLE merchant_pricing (
    merchant_id  TEXT        PRIMARY KEY,
    fee_bps      INTEGER     NOT NULL CHECK (fee_bps BETWEEN 0 AND 10000),
    gst_bps      INTEGER     NOT NULL DEFAULT 1800 CHECK (gst_bps BETWEEN 0 AND 10000),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Demo merchants: one on the 2% plan used in PaymentFlowTest, one on 1.75% (rounding shows up there).
INSERT INTO merchant_pricing (merchant_id, fee_bps) VALUES
    ('m_demo',    200),
    ('m_premium', 175);
