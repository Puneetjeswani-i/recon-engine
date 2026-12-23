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

## Fix 1: `reWriteBatchedInserts=true` (one setting)

The Postgres driver sent each row of a JDBC batch as its own `INSERT`. With this setting it packs up to 128 rows into
one `INSERT … VALUES (…),(…)`. No Java change (`spring.datasource.hikari.data-source-properties`).

| | Before | After fix 1 |
|---|---:|---:|
| save_results (2M rows) | 73.4 s | 27.7–29.9 s (**~2.5×**) |
| recon run | 82.3 s | 33.7–35.7 s (**~2.4×**) |
| bank file import (bonus: same batching) | 105.8 s | 46.3 s (**~2.3×**) |

Noise check: the untouched COPY step moved 17.3 s → 11.1 s between the two runs, so this machine varies by up to
~30%. A 2.5× change is well outside that. save_results is still ~83% of the run.

## Fix 2 tried: COPY for the results, then reverted

We streamed the 2M result rows with Postgres `COPY` instead of batched INSERTs.

| | Fix 1 | With COPY |
|---|---:|---:|
| save_results (2M rows) | 27.7–29.9 s | 23.6–26.0 s |
| recon run | 33.7–35.7 s | 29.7–33.1 s |

About 15%, inside this machine's ~30% noise. **Why so little:** the harness's own COPY writes 1M rows in ~12 s, so
~24 s for 2M is simply how fast this Postgres writes rows (WAL, the `(run_id, outcome)` index, foreign-key checks).
Fix 1 already removed the round trips; the rest is real per-row work that a faster way of sending can't remove.

**Reverted:** the gain isn't proven, and it cost ~70 lines of hand-made CSV (quotes, commas, NULL vs empty) plus the
Postgres driver as a compile dependency. Rule: keep an optimisation only when its measured gain is clearly bigger than
the noise and worth the complexity. The real next lever, if ever needed, is to write fewer rows (a design change),
not a faster way to write them.

## Result

| 1M transactions | Before | After |
|---|---:|---:|
| recon run | 82 s | **~35 s (2.4×)** |
| bank file import | 106 s | **~46 s (2.3×)** |

The win came from one driver setting. Matching itself was never the problem (~5%).

## Load test: the posting API (k6)

`load/post-entries.js` (k6, Docker image `grafana/k6`): each request posts one card capture, crediting one of 50
merchants (a realistic spread), and always touching the 3 shared accounts every real payment touches: bank clearing,
`pg_fees`, `gst_payable`. Ledger on this machine (4 CPUs), Postgres in docker compose, idempotency on.

| Virtual users | Throughput | avg | p95 | p99 | errors |
|---:|---:|---:|---:|---:|---:|
| 5 | 450/s | 9 ms | 18 ms | 28 ms | 0 |
| 10 | 509/s | 15 ms | 42 ms | 68 ms | 0 |
| **50 (main run, 75 s)** | **440/s** | **102 ms** | **178 ms** | **246 ms** | **0 of 33,061** |
| 100 | 521/s | 151 ms | 255 ms | 339 ms | 0 |
| 50, all on ONE merchant ("worst case") | 461/s | 90 ms | 160 ms | 210 ms | 0 |

SLO thresholds in the script (p95 < 500 ms, p99 < 1 s, < 1% errors): all passed.
After the runs: 0 unbalanced entries, and every account's balance snapshot equals the sum of its postings.

**Reading it.** Throughput stays at ~450–520/s whatever the number of users; only waiting grows (Little's law:
users = throughput × latency, 50 ≈ 470/s × 0.10 s). That is a queue: every payment updates the same 3 platform rows
(`pg_fees` etc.), and the atomic balance update from M2 lets only one transaction hold each row at a time. It's also why
the "one merchant" worst case is no worse: the requests were already lined up on the shared rows.

**Next lever (not built):** split a hot balance into N sub-rows (pick one at random, sum them on read), or update the
platform accounts' balances asynchronously from the postings. Either trades read simplicity for write throughput;
~500 payments/s (~43M a day) is plenty for this project.
