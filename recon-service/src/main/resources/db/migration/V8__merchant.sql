-- M7 rule 3: one bank line can pay MANY transactions of one merchant, so both sides need the merchant.
-- ledger_txns: from the entry's merchant_payable:<merchant>:<currency> posting. Rows stored before this
-- migration stay NULL until the projection is rebuilt (replay ledger.entries, see docs/ops.md).
ALTER TABLE ledger_txns ADD COLUMN merchant_id TEXT;
-- settlement_lines: set on aggregated lines (bank_ref HDFC/MID/<MERCHANT>), which have no payment_id.
ALTER TABLE settlement_lines ADD COLUMN merchant_id TEXT;
CREATE INDEX idx_ledger_txns_merchant ON ledger_txns (merchant_id, txn_date);
