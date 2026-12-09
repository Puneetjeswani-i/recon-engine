-- M7: some lines carry the bank's OWN reference (HDFCREF…) instead of ours, so we can't tell which payment they
-- belong to. They are still imported (the money is real): payment_id is NULL and bank_ref keeps what the bank
-- wrote. Fuzzy rules match them on amount + date; until then they show up as UNMATCHED_BANK.
ALTER TABLE settlement_lines ALTER COLUMN payment_id DROP NOT NULL;
ALTER TABLE match_results ALTER COLUMN payment_id DROP NOT NULL;
