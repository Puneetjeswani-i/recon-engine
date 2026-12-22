# Performance (M12)

Measured with `ReconPerformance` (opt-in): `./mvnw -pl recon-service test -Dtest=ReconPerformance -Dperf=true`.
1,000,000 transactions over 10 days (15% refunds), a realistic messy bank file from bank-sim, Postgres 17 in
Testcontainers (default settings), 4 CPUs. Recon runs twice; run 2 has a warm JVM and cache.

## Before (baseline)

| Step | Time |
|---|---|
| import bank file: 994,843 lines (Spring Batch) | 105.8 s |
| **recon run** (run 1 / run 2) | **84.5 s / 82.3 s** |

Where a recon run's time goes (run 2):

| Phase | ms | share |
|---|---:|---:|
| load_internal | 1,283 | 2% |
| load_bank | 1,733 | 2% |
| rule_EXACT | 4,461 | 5% |
| rule_AMOUNT_DATE + rule_PAYOUT | 65 | 0% |
| **save_results** (2,010,212 rows) | **73,406** | **89%** |
| sync_breaks | 1,015 | 1% |

The matching itself (all rules) is ~5%. Writing the results is ~89%.
