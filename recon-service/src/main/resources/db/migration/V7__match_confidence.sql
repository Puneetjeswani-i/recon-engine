-- M7: how sure the rule was. 1.00 for an exact match on our reference; lower for fuzzy rules. Null for leftovers.
ALTER TABLE match_results ADD COLUMN confidence NUMERIC(3, 2) CHECK (confidence > 0 AND confidence <= 1);
