# Ledger & Settlement Reconciliation Engine — Build Roadmap

Goal: build a fintech-grade double-entry ledger and reconciliation engine, piece by piece,
understanding every part. One milestone ≈ one to three Claude Code sessions.

Tick boxes as you go. Never start a milestone until the previous one's "Done when" is true.

---

## How every milestone runs (the loop)

1. **Learn first (no code).** Start a fresh session (`/clear`) and run `/milestone <N>`.
   Claude explains the concepts, then asks you 3–5 questions. Answer them before moving on.
2. **Plan.** Switch to plan mode (Shift+Tab) and ask for a plan for the milestone.
   Read it, push back, change it. Nothing is written until you approve.
3. **Build in small steps.** One class / one endpoint / one test at a time.
   You write the "core logic" pieces marked ✍️ yourself; Claude reviews them.
   Claude can write boilerplate (DTOs, config, migrations) — but you read every diff.
4. **Test.** `mvn verify` must be green. Break something on purpose and watch a test catch it.
5. **Explain it back.** Ask Claude: "Quiz me on what we just built." Fix your gaps.
6. **Log & commit.** Add 5–10 lines to `docs/learning-log.md` (what you learned, what confused you,
   one design decision and why). Commit with a clear message. Then `/clear`.

---

## Phase 0 — Foundation

### M0. Project setup
- **Learn:** Maven multi-module projects, Spring Boot auto-configuration, Docker Compose basics,
  why Flyway instead of `ddl-auto`.
- **Build:**
  - Install JDK 21, Maven, Docker Desktop, Node (later), Git. Create GitHub repo.
  - Generate project from start.spring.io (latest stable Spring Boot 3.x/4.x — check the site).
  - Modules: `common`, `ledger-service`, `recon-service` (dashboard + infra come later).
  - `docker-compose.yml`: PostgreSQL, Kafka (KRaft mode, no Zookeeper), Redis, Kafka UI.
  - Each service: health endpoint, Flyway baseline migration, `application.yml` per profile.
  - Copy `CLAUDE.md` and `.claude/commands/` from this pack into the repo root.
- **Done when:**
  - [x] `docker compose up` brings up Postgres, Kafka, Redis and Kafka UI, all healthy
  - [x] both services start; `/actuator/health` is UP and Flyway applied V1
  - [x] first commit pushed
  - [x] learning-log entry written

---

## Phase 1 — The ledger (correctness first)

### M1. Double-entry data model
- **Learn:** double-entry accounting (debit/credit, asset vs liability accounts), why money is
  stored as `BIGINT` paise / `BigDecimal` never `double`, immutable journals.
- **Build:**
  - Tables: `accounts`, `journal_entries`, `postings` (entry_id, account_id, direction, amount, currency).
  - ✍️ Domain rule: an entry is valid only if Σdebits == Σcredits per currency and has ≥ 2 postings.
  - `POST /entries`, `GET /accounts/{id}/balance`, `GET /accounts/{id}/postings`.
  - Account types for a payment flow: `customer_payable`, `merchant_payable`, `pg_fees`,
    `gst_payable`, `bank_settlement_clearing`.
- **Done when:**
  - [x] unit tests reject unbalanced entries (`JournalEntryTest`: 11 cases, rule ✍️ written by me)
  - [x] one full payment (capture → fee → GST → merchant) posts correctly and balances are right (`PaymentFlowTest`)
  - [x] learning-log entry written

### M2. Idempotency & concurrency
- **Learn:** idempotency keys, isolation levels, `SELECT … FOR UPDATE` vs optimistic locking (`@Version`),
  the "hot account" problem, lost updates.
- **Build:**
  - `Idempotency-Key` header → stored with request hash; replay returns the original response.
  - ✍️ Choose a locking strategy and write an ADR (`docs/adr/0001-locking.md`) explaining why.
  - Balance snapshots table so balance reads don't scan all postings.
  - Testcontainers test: 500 concurrent threads posting to the same account → final balance exact.
- **Done when:**
  - [x] concurrency test passes 10 runs in a row (`BalanceConcurrencyTest`: 500 threads → one hot account, exact 125,250 every run;
        the naive read→add→write version lost ~90% of the money in 10/10 runs)
  - [x] duplicate requests never double-post (`IdempotencyApiTest`, `IdempotencyConcurrencyTest`: 20 simultaneous same-key requests → 1 entry)
  - [x] ADR written (`docs/adr/0001-locking.md`, ✍️ by me)
  - [x] learning-log entry written

### M3. Property-based tests for ledger invariants
- **Learn:** property-based testing (jqwik), invariants vs examples.
- **Build:** ✍️ properties: "sum of all balances is always zero", "replaying the journal rebuilds
  identical balances", "no entry is ever modified after commit".
- **Done when:**
  - [x] jqwik runs 1000+ generated scenarios green (~1,100 random post/retry/reverse stories against real
        Postgres per `mvn verify`, plus 30,000 pure-Java tries)
  - [x] "sum of all balances is zero": `moneyIsConserved` (Σ debits − credits = 0 per currency, ✍️ by me)
  - [x] "replay rebuilds identical balances": `snapshotAlwaysEqualsReplay`, checked after every operation (✍️ by me);
        a deliberate netting bug was caught on try 1 and shrunk to Dr 1, Dr 1, Cr 1, Cr 1 on one account
  - [x] "no entry is ever modified": `thePastNeverChanges`, fingerprint of earlier entries after every op (✍️ by me)
  - [x] `requireBalanced` properties (P1–P3, 10,000 tries each); jqwik found the long-overflow case on its own
  - [x] learning-log entry written

---

## Phase 2 — Getting data in

### M4. Payment events from Kafka
- **Learn:** consumer groups, partitions & ordering keys, at-least-once delivery, idempotent consumers,
  dead-letter topics, the Transactional Outbox (you used it in the gateway — now on the consumer side).
- **Build:**
  - Event schema: `PaymentCaptured`, `RefundProcessed`, `ChargebackRaised` (version field included).
  - If your payment gateway isn't wired yet, build a small **event simulator** that produces realistic traffic.
  - `ledger-service` consumes events → posts journal entries; dedupe on event ID; DLQ after N retries.
  - Ledger publishes `EntryPosted` via outbox for `recon-service`.
- **Done when:**
  - [x] kill the consumer mid-stream, restart it, and balances are still exact (`KillTheConsumerTest`: the ledger
        runs as its own JVM and is `kill -9`'d at ~30% and ~65% of 1,000 messages; all 900 distinct events posted
        exactly once, every balance exact to the paisa)
  - [x] events in `common` (JSON, `version`, validated); simulator module (`./mvnw -pl simulator -am spring-boot:run`)
  - [x] dedupe on eventId in the same transaction (`processed_events`); permanent errors → DLT at once,
        temporary → exponential backoff, then DLT
  - [x] fee/GST from `merchant_pricing`, HALF_UP in basis points (`Fees.percentOf`, ✍️ by me); per-merchant payables;
        refunds + chargebacks capped at the captured amount (advisory lock per payment)
  - [x] `EntryPosted` via transactional outbox, `FOR UPDATE SKIP LOCKED` poller
  - [x] learning-log entry written
  - Live run: 1,000 simulated events → 956 entries + 44 duplicates skipped, DLT empty, trial balance 0
    (`docs/screenshots/m4-*.png`)

### M5. Bank settlement file ingestion
- **Learn:** how settlements really work (T+1, net of MDR + GST, batched payouts, late refunds),
  Spring Batch (jobs, steps, chunk processing, restartability).
- **Build:**
  - ✍️ **Fake bank file generator**: from simulator data, produce settlement CSVs with realistic messiness —
    fee deductions, rounding, batching many txns into one payout, missing rows, duplicates, delayed rows,
    reference formats that differ from yours.
  - Spring Batch job: read CSV → validate → store in `settlement_lines` (raw + normalized).
  - Job is restartable: crash it halfway, restart, no duplicate lines.
  - Bonus: ISO 20022 `camt.053` XML reader.
- **Done when:**
  - [x] a 100k-line file imports; a forced crash + restart produces identical results (`CrashAndRestartTest`:
        100,001 lines, crash in chunk 43, the restart reads only the remaining 58,001 and equals a clean import
        line for line, ~6 s)
  - [x] fake bank file generator (`simulator`, `BankFileCli`; conventions ✍️ by me) with a truth file of injected
        issues: missing, duplicated, delayed rows, batched UTR payouts, truncated bank fees, HDFC refs, dd-MM-yyyy
  - [x] Spring Batch import: SHA-256 duplicate-file check, raw + normalized lines, bad lines → `settlement_rejects`,
        more than max(10, 1%) rejects fails the file; `POST /settlement-files` upload API
  - [ ] bonus: ISO 20022 `camt.053` reader (skipped for now)
  - [x] learning-log entry written

---

## Phase 3 — The reconciliation engine (the heart)

### M6. Matching v1 — exact matching
- **Learn:** reconciliation states, recon runs as first-class objects, matching as a pipeline of rules.
- **Build:**
  - `recon_runs`, `match_results` (matched / unmatched_internal / unmatched_bank / duplicate).
  - ✍️ Rule 1: exact match on normalized reference + amount.
  - `POST /recon-runs` (date range), `GET /recon-runs/{id}/summary`.
- **Done when:** on clean generated data, 100% match; known injected issues show up as unmatched.
  - [x] recon-service builds its own copy of the internal side from `ledger.entries` (`ledger_txns`, reversals
        kept separately because they can arrive first)
  - [x] runs over a transaction-date period, immutable; rule pipeline with an "every item out exactly once" check;
        `POST /recon-runs`, `GET /recon-runs/{id}/summary`, `GET /recon-runs/{id}/results?outcome=`
  - [x] ✍️ `ExactMatchRule`: (payment, type, gross) paired one-to-one by count, so two equal refunds are two
        matches and one refund reported twice is a DUPLICATE
  - [x] `ReconAgainstBankFileTest` (bank generator moved to the plain `bank-sim` module): clean file 100% MATCHED;
        messy file → missing + delayed unmatched after the T+1 file, only the missing ones after the late file,
        duplicates as DUPLICATE
  - [x] live run on the M4 data: 956 txns, 949 MATCHED, 7 UNMATCHED_INTERNAL = exactly the 7 MISSING in the
        truth file, both injected duplicates flagged (plus 948 from the hand-broken copy imported in M5)
  - [x] learning-log entry written

### M7. Matching v2 — fuzzy & one-to-many
- **Learn:** tolerance matching, expected-fee calculation, subset matching and why it explodes
  combinatorially (and how to bound it).
- **Build:**
  - ✍️ Rule 2: amount within expected MDR + GST tolerance, date window ±N days.
  - ✍️ Rule 3: one bank payout ↔ many internal txns (group by merchant + settlement date first).
  - Rule ordering + confidence score per match; every match records *which rule* matched it.
- **Done when:** match rate on messy generated data is measured and reported per rule.
  - [x] messier bank (`bank-sim`): mangled references (bank's own HDFCREF…), dates shifted by its 23:00 cut-off,
        aggregated merchants (one line per type and day, `HDFC/MID/<MERCHANT>`), all in the truth file
  - [x] ±1 day window on both sides, and every result belongs to exactly one run (ours by our txn date, the bank's by
        its line date), so nothing is reported twice; `confidence` per match
  - [x] ✍️ Rule 2 `AmountDateRule`: reference-less lines on type + gross + date ±1, only if unambiguous BOTH ways
  - [x] ✍️ Rule 3 `PayoutRule`: one payout ↔ many txns of a merchant/type/day: whole group (0.95) or all but exactly
        one (0.80), O(n); anything else goes to a human
  - [x] measured per rule (test, realistic mess, 3,499 txns): EXACT 3,307 + AMOUNT_DATE 26 + PAYOUT 138 = 99.20%;
        the 28 unmatched are exactly the 28 the bank never paid. `GET /recon-runs/{id}/summary` → `matchedByRule`
  - [x] live run (M4 data, m_premium aggregated, projection rebuilt by replay): EXACT 474, AMOUNT_DATE 6, PAYOUT 76;
        the m_premium SALE payout had 4 payments missing, beyond the bound → 1 UNMATCHED_BANK + its 392 sales
        unmatched (58.16%). Correctly not guessed: a break for M8
  - [x] learning-log entry written

### M8. Breaks, adjustments & maker-checker
- **Learn:** Spring Security with JWT + roles, maker-checker (four-eyes) controls, audit trails.
- **Build:**
  - Break queue API: list / filter / assign / comment.
  - Roles: `OPS_MAKER`, `OPS_CHECKER`, `ADMIN`. Maker proposes an adjustment; a *different*
    checker approves; only then does it post to the ledger.
  - ✍️ Rule: a user can never approve their own adjustment (enforced in the domain, not just the UI).
  - Append-only audit log of every action.
- **Done when:** security tests prove each role can only do what it should.
- **Done:**
  - [x] users, `POST /auth/login`, HS256 JWTs (1h) with roles; same 401 for wrong password / unknown / disabled user;
        ADMIN manages users and runs the system but can never move money
  - [x] breaks as work items, one active per unmatched item; a run opens, refreshes and auto-resolves the breaks of
        its period; list / filter / assign / comment API
  - [x] audit log append-only: a DB trigger rejects UPDATE, DELETE and TRUNCATE; audit writes join the caller's
        transaction (`MANDATORY`), so an action and its audit row commit together or not at all
  - [x] adjustments: maker proposes (WRITE_OFF / SUSPENSE / REFUND_TO_BANK, fixed by break kind), a different
        checker approves or rejects; posted after commit over HTTP with `Idempotency-Key: adjustment-<id>`,
        retried by a scheduler until the ledger takes it
  - [x] ✍️ four-eyes rule in `Adjustment.checkCanBeDecidedBy` (state first, then person), backed by a DB CHECK
        `checker_id <> maker_id`
  - [x] ✍️ `RoleMatrixTest`: the policy as one table, every endpoint × maker / checker / admin / no token (76
        cases), plus a test that fails if a controller has an endpoint the table doesn't list
  - [ ] known gap: a POSTED write-off whose item later matches (the bank paid after all) needs a reversal
        adjustment; today the break stays resolved and the ledger keeps the write-off
  - [x] learning-log entry written

---

## Phase 4 — UI & AI

### M9. Ops dashboard (React + TypeScript)
- **Build:** recon run summary (match rate per rule), break queue with filters, break detail
  (internal vs bank side-by-side), adjustment approval screen. Login with roles.
- **Done when:** you can run a full recon and resolve a break end-to-end from the browser.
- **Done:**
  - [x] `ops-dashboard`: Vite + React + TypeScript; dev server proxies `/api` to recon, so one origin and no CORS
  - [x] ✍️ login; the token lives in memory only (a refresh logs you out, but no script can read it from storage)
  - [x] React Router: every screen has a URL (`/runs/5`, `/breaks/952`); TanStack Query for loading, errors, caching
  - [x] ✍️ run screen: start a run, summary with match rate per rule and outcomes in ₹
  - [x] ✍️ break queue with filters in the URL (`/breaks?kind=UNMATCHED_INTERNAL&assignee=me`): shareable, back button works
  - [x] ✍️ break detail: our side vs the bank's, assign, comment, audit history, maker proposes the fixed adjustment;
        backend gained `GET /adjustments?breakId=` (tested)
  - [x] ✍️ approvals: checkers approve or reject (a note is required to reject); your own proposal shows why you
        can't decide it, and the server's 403 still guards it
  - [x] end-to-end in a real browser: alice runs recon (99.27%) → proposes a write-off → bob approves → break
        RESOLVED and the ledger holds DEBIT recon_write_off / CREDIT bank_settlement_clearing ₹707.11
  - [ ] not yet: the dashboard has no automated tests or CI build (the end-to-end checks were Playwright scripts
        run by hand)
  - [x] learning-log entry written

### M10. AI break classifier (Spring AI + Ollama)
- **Learn:** Spring AI, structured output, prompt design, building a small eval set.
- **Build:**
  - For each break, send both sides + context → model returns JSON constrained to a schema:
    `{ category: enum[MDR_DEDUCTION, REFUND_PENDING, DUPLICATE, TIMING, UNKNOWN], confidence, explanation }`.
  - ✍️ Label 50–100 breaks by hand → measure accuracy. AI only *suggests*; humans still approve.
- **Done when:** you have an accuracy number and the dashboard shows the suggestion + reason.
- **Done:**
  - [x] Ollama in docker compose with a small local model (qwen2.5:3b on CPU); Spring AI `ChatClient` with
        structured output: the answer is forced into the `{category, confidence, explanation}` JSON schema
  - [x] bank-sim makes every kind of break (fee taken off, refund pending, duplicate, after cut-off, unknown) and writes
        a truth file with the cause (✍️ the cause mapping)
  - [x] code gathers the facts (`EvidenceBuilder`: other side, fee gap ✍️, posting time vs cut-off), the model only decides;
        `RulesClassifier` is the baseline
  - [x] ✍️ exam on 200 real breaks, 40 per cause (`docs/eval/`): **rules 98.0%, AI 78.5%**; 50 labelled by hand
  - [x] `GET /breaks/{id}/suggestion?by=rules|ai` (tested, in the role matrix); the break page shows the rules' answer,
        the AI on request, the reason, the facts, and a warning when they disagree. Checked in a real browser
  - [x] learning-log entry written

---

## Phase 5 — Production-grade

### M11. Observability
- **Build:** Micrometer metrics (match rate, recon duration, consumer lag, DLQ size),
  Prometheus + Grafana dashboard, OpenTelemetry tracing across ledger → Kafka → recon, structured JSON logs.
- **Done when:** you can follow one payment's trace across services in the UI.
- **Done:**
  - [x] `grafana/otel-lgtm` in docker compose (Grafana :3000, Prometheus, Tempo, Loki in one container); both services
        send metrics and traces over OTLP (on in the `local` profile, off in tests)
  - [x] ✍️ business metrics in `ReconMetrics`: run duration (Timer), results by outcome (Counter), match rate and open
        breaks (Gauges), tested in `ReconRunTest`
  - [x] one payment = one trace: Kafka observation on sender and listener; the outbox stores the W3C `traceparent` and
        the poller resumes it (`TraceCarrierTest`). Seen in Tempo: ledger → Kafka → recon, 2 services, 3 spans
  - [x] Kafka consumer lag (from the client) and a dead-letter counter in both services (tested)
  - [x] JSON logs in `prod` with `traceId`/`spanId` and key-value fields (`runId`, `matched`)
  - [x] ✍️ Grafana dashboard as code (`docker/grafana/recon-dashboard.json`, PromQL blanks by me): match rate, open
        breaks, lag, dead letters, average run time, unmatched per minute
  - [ ] open: ship logs to Loki (needs a log collector, M13) and alert rules
  - [x] learning-log entry written

### M12. Performance
- **Build:** generate 1M transactions; time a full recon; profile; fix (batch inserts, indexes,
  partitioning by date, chunk size). k6 or Gatling load test on the posting API.
- **Done when:** you have before/after numbers written in `docs/performance.md`.
- **Done:**
  - [x] 1M-transaction harness (`ReconPerformance`, opt-in) and phase timings in every recon run (logs + metrics)
  - [x] baseline: recon 82 s, 89% writing 2M result rows; my guess (saving results) was right
  - [x] fix 1: `reWriteBatchedInserts`: recon 82 s → ~35 s, bank import 106 s → ~46 s
  - [x] fix 2 tried (COPY): ~15%, inside the noise; reverted and the reason recorded
  - [x] k6 load test on `POST /entries`: ~450–520 payments/s, p95 178 ms at 50 users, 0 errors, books still
        balance; the ceiling is the queue on shared hot rows
  - [x] learning-log entry written

### M13. Kubernetes & CI/CD
- **Build:** Dockerfiles (multi-stage), Helm chart, run on minikube/k3d; GitHub Actions:
  build → test (Testcontainers) → image build.
- **Done when:** a push to `main` runs the full pipeline green.
- **Done:**
  - [x] one multi-stage `docker/service.Dockerfile` for both services: layered jar, JRE only, numeric non-root user
  - [x] probes: liveness (restart) checks only the app; readiness (traffic) includes the DB, so a DB outage pauses
        traffic instead of causing a restart loop (verified: DB down → liveness 200, readiness 503)
  - [x] Helm chart `k8s/recon-engine` (Deployment + Service per app, Secret with required values, no defaults)
  - [x] GitHub Actions: tests → dashboard lint/build → build images → kind → helm install → smoke test → kill a
        pod and watch Kubernetes replace it; green on `main`
  - [ ] later: images pushed to a registry (ghcr.io), Loki log shipping and alerts (M11 leftovers)

### M14. Ship it
- README with architecture diagram, setup in 3 commands, demo GIF/video, ADRs, performance numbers.
- Write 3 resume bullets using *your measured numbers*.
- **Done:**
  - [x] README: what and why first, measured numbers, Mermaid diagram, design decisions, known limits
  - [x] the whole app in containers with one command, plus `scripts/demo-data.sh` for a realistic day of data
  - [x] demo GIF of the full flow: run → break → propose (Alice) → approve (Bob)
  - [x] 3 resume bullets with the measured numbers

---

## Phase 6: Connect the payment gateway (6 days + 1 spare)
Goal: a payment captured in [razorpay-microservices](https://github.com/Puneetjeswani-i/razorpay-microservices)
appears in the ledger by itself, and is checked against the bank.

```
gateway (moves money) → Kafka payments.events → gateway-adapter → Kafka payments → ledger → recon
```

### M15. Events you can trust (day 1, gateway repo)
- **Why:** the ledger ignores repeated events by their id, but the gateway's messages have no id, time or version.
  Also, its outbox gives up after 3 failed tries (~15 s), so a short Kafka outage loses a payment from the books.
- **Build:** `eventId` (the outbox row's id), `occurredAt` and `version` in every message. A failed send is retried
  until it works, and later events of the same merchant wait behind it, so a refund can't overtake its payment.
- **Learn:** event contracts, backward-compatible changes, ordering in an outbox.
- **Done when:** a test sends one event twice with the same id; a test with Kafka down for a while loses nothing and
  keeps the order; the gateway's own webhooks still work.

### M16. The adapter (day 2)
- **Why:** the two systems speak different languages. A translator in the middle means neither has to know the other.
- **Build:** new module `gateway-adapter`: `CAPTURED` → `PaymentCaptured`, `REFUNDED` → `RefundProcessed`, all other
  statuses ignored. Keeps the event id, uses `pay_<uuid>` as the Kafka key, sends unreadable messages to a DLT.
- **Learn:** anti-corruption layer, consume-transform-produce, why the same id must travel all the way.
- **Done when:** tests on real Kafka cover each status, a duplicate, a bad message, and a crash between read and send.

### M17. Merchants, fees and the first real payment (day 3)
- **Why:** the ledger refuses a merchant with no fee setting, and gateway merchants are new to it.
- **Build:** a fee setting for gateway merchants (2% + 18% GST, as the gateway charges). Fix the port clashes
  (5432, 6379, 8080) so both systems run on one machine.
- **Learn:** failing safely vs a default, running two systems together.
- **Done when:** one payment and one refund made through the gateway's API show up as the right ledger entries.

### M18. Paying the merchant (day 4)
- **Why:** the gateway pays merchants, but the ledger never hears of it, so "owed to merchant" only grows.
- **Build:** the settlement event carries gross, fee and GST; a new payout entry reduces what we owe the merchant.
  The gateway rounds the fee once per batch and the ledger once per payment, so decide where the odd paise go.
- **Learn:** payout accounting, rounding differences, adding an event type safely.
- **Done when:** after a payout the merchant's balance is exactly zero, including a batch where rounding differs.

### M19. Check it against the bank (day 5)
- **Why:** this is the point of the whole project: did the bank really pay for those gateway payments?
- **Build:** a bank file generated from gateway payments, with a few problems put in on purpose, then a recon run.
- **Learn:** testing a flow across two systems, finding a problem by following one trace.
- **Done when:** clean payments match, and each planted problem becomes the right kind of break.

### M20. Break it, then show it (day 6)
- **Build:** failure tests (kill the adapter, stop Kafka, replay every event), one-command demo, both READMEs,
  CV line and new interview questions.
- **Done when:** after every failure the totals in the gateway and the ledger are equal, and the demo runs on an
  empty database.

Day 7 is spare: catch-up and interview revision.

---

## Suggested pace
~2 milestones/week alongside college → ~7–8 weeks. Don't rush M1–M3 and M6–M7; that's where
interview questions will come from.
