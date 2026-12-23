-- M12 load test: 50 extra merchant accounts so the load is spread like real traffic.
-- Run once against the LOCAL ledger database (idempotent):
--   docker compose exec -T postgres psql -U postgres -d ledger < load/seed-merchants.sql
INSERT INTO accounts (code, name, type, currency)
SELECT 'merchant_payable:m_load_' || n || ':INR', 'Load-test merchant ' || n, 'LIABILITY', 'INR'
FROM generate_series(1, 50) AS n
ON CONFLICT (code) DO NOTHING;
