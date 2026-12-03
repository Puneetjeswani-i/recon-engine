-- V1: baseline for the ledger database. Intentionally creates nothing.
-- Flyway records this version in flyway_schema_history, so the schema has a known starting point
-- and we can prove migrations run on startup. Real tables arrive in later milestones as NEW files
-- (V2__..., V3__...). Never edit a migration after it has been applied.
SELECT 1;
