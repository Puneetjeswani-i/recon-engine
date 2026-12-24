# Revision notes: recon-engine, M0–M11

Short notes to revise from. For each milestone: **what we built**, **the ideas to remember**, and **one
interview question** with a short answer. The details are in `learning-log.md`.

**The project in one line:** a payment company's ledger (who owes whom) plus a reconciliation engine that
checks every rupee in our books against the bank's settlement file and helps people fix the differences.

```
payments (Kafka) → LEDGER (double-entry) → outbox → Kafka → RECON ← bank settlement file (CSV)
                                                         ↓
                                matching → breaks → maker proposes fix → checker approves → ledger
                                                         ↓
                           ops dashboard (React) · AI suggests a cause · metrics, traces, logs
```

---

## Phase 0: Foundation

### M0. Project setup
- **Built:** a Maven multi-module repo (`common`, `ledger-service`, `recon-service`), Java 21 + Spring Boot, and a
  docker compose with Postgres, Kafka and Redis. Flyway creates the database tables.
- **Remember:**
  - Flyway saves a checksum for every migration. **Never edit an applied migration**; add a new one.
  - Each service has **its own database**, so services can't reach into each other's tables.
  - Inside a container, `localhost` means that container itself, not your laptop.
- **Q:** Why not `ddl-auto=update`? **A:** Hibernate guesses the change, and you can't review it, version it or
  roll it back. Migrations are explicit and repeatable.

---

## Phase 1: The ledger (correctness first)

### M1. Double-entry core
- **Built:** accounts, journal entries and postings. A rule that every entry **balances**. APIs for post, reverse,
  balance and postings. A full ₹1000 payment flow: capture → fee → GST → merchant.
- **Remember:**
  - Every rupee leaves one account and lands in another, so **debits = credits** in every entry, per currency.
  - Money is a `long` in **paise**, never `double`, because 0.1 + 0.2 ≠ 0.3.
  - The journal is **append-only**: DB triggers block UPDATE and DELETE. A mistake is fixed by a new
    **reversing entry**, never by editing.
- **Q:** Why is a merchant payable a credit balance? **A:** It's a liability (money we owe), and liabilities
  grow on the credit side.

### M2. Idempotency & concurrency
- **Built:** an `Idempotency-Key` on write APIs, a running balance table, a 500-thread test on one hot account,
  and ADR 0001 (yours).
- **Remember:**
  - **Idempotency:** store the key and a hash of the request in the same transaction. A retry gets the
    original answer and doesn't post twice.
  - **Lost update:** two threads read 1000, one adds 200, the other adds 50, and you end with 1200 instead of
    1250. Fixed with an atomic `UPDATE … SET total = total + delta`.
  - **Deadlock:** two transactions lock the same rows in opposite order. Fix: always lock in ascending id order.
- **Q:** Optimistic or pessimistic locking for a hot account? **A:** An atomic update or pessimistic lock.
  Optimistic retries explode when everyone writes the same row.

### M3. Property-based tests (jqwik)
- **Built:** random generators for entries; 10,000 random tries per rule; random post/retry/reverse stories
  against real Postgres. Your 3 properties: **money is conserved**, **snapshot = replay**, **the past never
  changes**.
- **Remember:**
  - An example test checks the cases you thought of. A **property** checks a rule over cases you didn't think of.
  - **Shrinking** turns a huge random failure into the smallest example that still fails.
  - **Break the code on purpose once** to prove a test can fail. Your first property passed while checking nothing.
- **Q:** What did jqwik find? **A:** A `long` overflow and an "ALL currency" bug that no example test had.

---

## Phase 2: Getting data in

### M4. Payment events from Kafka
- **Built:** payment events, a Kafka consumer that posts one entry per event, retries plus a dead-letter topic,
  refunds and chargebacks, a **transactional outbox** that announces `EntryPosted`, and a traffic simulator.
  `Fees.percentOf` is yours.
- **Remember:**
  - Kafka keeps order **only within a partition**, so the key is `paymentId` and a refund can't overtake its
    capture.
  - **At-least-once delivery + dedupe on eventId in the same transaction = exactly-once effects.** Proved by
    `kill -9`-ing the consumer mid-stream: every balance stayed exact.
  - **Permanent errors** (bad JSON, unknown merchant) go to the DLT at once. **Temporary errors** (DB down) are
    retried with backoff.
  - **Outbox:** write the message in the same DB transaction and send it later. `FOR UPDATE SKIP LOCKED` lets
    several pollers share the work.
- **Q:** Why not save to the DB and then call `kafka.send()`? **A:** A crash between the two leaves them out of
  sync. The outbox makes "saved" and "will be sent" a single commit.

### M5. Bank settlement file ingestion
- **Built:** a fake HDFC bank file generator (`bank-sim`, with a **truth file** of every injected problem) and a
  **Spring Batch** import with an upload API. Bank conventions are yours.
- **Remember:**
  - Real settlement is **late** (T+1), **batched** (one UTR pays hundreds of transactions) and **net** of the
    bank's fee.
  - Spring Batch saves the reader's position in the **same transaction** as each chunk, so a restart resumes
    where it stopped.
  - Keep the **raw line** next to the parsed columns: it's the evidence.
  - A date parser must be **strict**, or 31-02 quietly becomes 3 March.
  - SHA-256 refuses a byte-identical re-upload before parsing anything.
- **Q:** How does a restarted import avoid duplicates? **A:** Two layers: the saved reader position (don't
  re-read) and a `UNIQUE(file_id, line_number)` constraint (ignore a row if it's re-read anyway).

---

## Phase 3: The reconciliation engine

### M6. Matching v1: exact
- **Built:** recon's own copy of our transactions (it consumes `ledger.entries`), **recon runs** as permanent
  records, a rule pipeline, and `ExactMatchRule` (yours).
- **Remember:**
  - Match on **gross**. The bank's fee is checked separately; matching on net would turn every paisa of rounding
    into a break.
  - Two partial refunds of ₹300 are **not** duplicates. Pair items one-to-one with a queue per key (`poll()`, not
    `peek()`).
  - Runs are **immutable history**. A late bank line gets matched in a **new** run.
  - After each rule, the service checks that **every item comes out exactly once**.
- **Q:** Why does recon keep its own copy of ledger data? **A:** Services don't share databases. Recon builds a
  projection from the topic and can rebuild it by replaying the topic.

### M7. Matching v2: fuzzy & one-to-many
- **Built:** a messier bank (mangled references, shifted dates, payouts that pay many sales at once), a ±1 day
  window, a confidence score per match, `AmountDateRule` and `PayoutRule` (both yours), and match rate per rule.
- **Remember:**
  - **Strictest rule first.** A fuzzy rule running first can steal an exact match.
  - A fuzzy match must be **unambiguous both ways**; otherwise give it to a human.
  - Subset matching explodes (C(396,4) ≈ 10⁹ combinations), so **bound it** and hand the rest to a person.
  - An unreadable reference is safer than a misread one.
- **Q:** What do you do when a match is ambiguous? **A:** Don't guess. Leave it unmatched as a break for a human;
  a wrong match is worse than no match.

### M8. Breaks, adjustments & maker-checker
- **Built:** users + **JWT** roles (MAKER, CHECKER, ADMIN), breaks as a work queue, an **append-only audit log**,
  adjustments that post to the ledger, the **four-eyes rule** (yours) and the **role matrix test** (yours).
- **Remember:**
  - **Segregation of duties:** the maker proposes, the checker approves, nobody approves their own proposal, and
    the admin runs the system but can't move money.
  - Enforce rules where they can't be skipped: in the **domain** *and* as a **DB CHECK**. The audit log is
    append-only by trigger.
  - Check **state before person**: approving an already-approved adjustment gives 409, not 403.
  - **Never call another service inside a DB transaction.** Commit, then post with an Idempotency-Key; a
    scheduler retries if the call fails.
  - **The role matrix** is a table of endpoint × role → allowed/403. Its coverage check fails if a new endpoint
    isn't in the table.
- **Q:** 401 vs 403? **A:** 401 = "who are you?" (no or bad token). 403 = "I know you, but you're not allowed."

---

## Phase 4: UI & AI

### M9. Ops dashboard (React + TypeScript)
- **Built:** login, runs, the break queue with filters, break detail (our side vs the bank's side), proposing a
  fix, and approvals. All of it calls the existing APIs.
- **Remember (in Spring terms):**
  - A component is a function that returns the screen.
  - `useState` is a field with a setter that redraws the screen.
  - `useParams` = `@PathVariable`, `useSearchParams` = `@RequestParam`.
  - `useQuery` = a GET with a cache, `useMutation` = a POST.
  - After a write, `invalidateQueries` (like `@CacheEvict`) refreshes the cached data.
  - **The UI is not security.** Hiding a button is convenience; the server's 403 is the real protection.
  - The token is kept **in memory**: a refresh logs you out, but no script can steal it from storage.
- **Q:** Why put filters in the URL? **A:** The link can be shared, the back button works, and a refresh keeps
  the view.

### M10. AI break classifier (Spring AI + Ollama)
- **Built:** a local model (qwen2.5:3b), **structured JSON output**, code that **gathers the facts**
  (`EvidenceBuilder`), a **rules baseline**, an **exam on 200 breaks**, and a "Likely cause" card (rules first, AI
  on request, a warning when they disagree).
- **Result:** **rules 98%, AI 78.5%**, you 10/10. The AI never said UNKNOWN and called those TIMING with
  confidence 1.00.
- **Remember:**
  - **Measure before trusting:** an answer key, a balanced sample and a **confusion matrix** (which mistakes, not
    just how many).
  - **AI can be confidently wrong.** Its confidence number tells you nothing about whether it's right.
  - **Code gathers facts, AI decides.** If you can write the rule as an `if`, use the `if`.
  - **AI only suggests;** maker-checker still guards the money.
- **Q:** How would you evaluate an LLM feature? **A:** A labelled set, per-class accuracy, a confusion matrix, a
  simple baseline to beat, and look at the failures one by one.

---

## Phase 5: Production-grade

### M11. Observability
- **Built:** one LGTM container (Grafana, Prometheus, Tempo, Loki). Metrics and traces over OTLP. Business
  metrics (yours). **One payment = one trace** across ledger → Kafka → recon. Kafka lag, dead-letter counts, JSON
  logs, and a Grafana dashboard kept in git (PromQL yours).
- **Remember:**
  - **Metrics** = how many / how fast over time. **Traces** = what happened to *this* payment. **Logs** = what
    exactly was said.
  - **Counter** only goes up · **Gauge** is a reading now · **Timer** is a stopwatch (count + total + max).
  - A trace crosses services in the `traceparent` header but **dies when work moves to another thread later**.
    The outbox now stores the trace id and resumes it.
  - PromQL: average = `rate(_sum) / rate(_count)`; counter growth = `increase()`; a 0..1 gauge × 100 = %.
- **Q:** A payment was captured but recon never saw it. Where do you look? **A:** Find its trace: it shows the
  exact hop where it stopped. Then check lag and dead letters for that topic.

---

## Still to come
- **M12 Performance:** 1M transactions, profile, fix, before/after numbers.
- **M13 Kubernetes & CI/CD:** Docker images, Helm, GitHub Actions.
- **M14 Ship it:** README, architecture diagram, demo.

## M12 — Performance
- **What:** measured recon on 1M transactions, found the slow part, fixed it, and load-tested the posting API.
- **Key idea:** measure first. Matching was 5% of the time; saving 2M result rows was 89%.
- **Fix:** `reWriteBatchedInserts=true` (driver sends 128 rows per INSERT) → recon 82 s → ~35 s.
- **Tried and reverted:** COPY. The gain (~15%) was inside the run-to-run noise: not worth the code.
- **Load test (k6):** ~500 payments/s, p95 178 ms at 50 users, 0 errors. Throughput stays flat while waiting grows
  = a queue on the shared hot rows (Little's law: users = throughput × latency).

## M13 — Kubernetes & CI/CD
- **What:** packaged both services as Docker images, described the deployment as a Helm chart, and made GitHub
  build, test and deploy everything on each push.
- **Docker:** multi-stage (build with JDK, run on JRE), layered jar, numeric non-root user.
- **Kubernetes:** Deployment = "keep N copies running"; Service = a stable address; Secret = passwords.
- **Probes:** liveness → restart (app-only); readiness → stop traffic (includes the DB).
- **CI:** tests → dashboard → images → kind cluster → helm install → smoke test → kill a pod, see it come back.
