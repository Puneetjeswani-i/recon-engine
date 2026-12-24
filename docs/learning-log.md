# Learning log

5–10 lines per milestone: what I built, what I learned, what confused me, one design decision and why.

## M0 — Project setup
- **Built:** Maven multi-module repo (`common`, `ledger-service`, `recon-service`) on Java 21 + Spring Boot 4,
  docker compose with Postgres, Kafka (KRaft), Redis and Kafka UI, Flyway V1 in each service, health tests.
- **Learned:** `@SpringBootApplication` = configuration + component scan + auto-configuration. Flyway keeps a
  history table with a checksum per migration, so an applied migration must never be edited.
- **Learned:** `common` has no main class because it's a library the services use, not an app you run.
- **Confused me:** Kafka's two listeners. Containers talk to `kafka:29092` (INTERNAL); my laptop uses
  `localhost:9092` (EXTERNAL). Inside a container, `localhost` means that container itself.
- **Decision:** one database *per service* (ledger, recon) in one Postgres, so services can't reach into
  each other's tables.

## M1 — Double-entry core
- **Built:** accounts, journal entries and postings (Flyway V2), `JournalEntry.requireBalanced` (✍️ me),
  post / reverse / balance / postings API with ProblemDetail errors, a full ₹1000 payment flow test.
- **Learned:** debit = left, credit = right. Assets go up with a debit; liabilities and revenue go up with a
  credit. "Merchant payable" is a liability because it's money we owe the merchant.
- **Learned:** an entry must balance *per currency*; ₹1 against $1 is not balanced.
- **Learned:** `Math.addExact` throws `ArithmeticException` on overflow instead of silently wrapping.
- **Confused me:** debit/credit took several tries. What clicked: every rupee leaves one account and lands in
  another, and the two sides must be equal.
- **Decisions:** money as `long` paise (never `double`); a direction column + positive amount; journal
  is append-only (DB triggers block UPDATE/DELETE), and corrections are new reversing entries.

## M2 — Idempotency & concurrency
- **Built:** `Idempotency-Key` (key + request hash stored in the same transaction; replay returns the
  original response), `account_balances` snapshot table, 500-thread concurrency test, ADR 0001 (✍️ me).
- **Learned:** lost update: two transactions read ₹1000, add 200 and 50, and the result is 1200 or 1050
  instead of 1250. The naive version lost ~90% of the money in the test.
- **Learned:** deadlock happens when two transactions lock the same rows in opposite order. Locking in
  ascending account-id order prevents it.
- **Learned:** `INSERT … ON CONFLICT DO NOTHING` makes a second same-key request wait for the first.
- **Decision:** atomic `UPDATE … SET total = total + delta` (option A) over optimistic locking, because hot
  accounts like `pg_fees` would make optimistic retries explode under load. Balance updates run last.

## M3 — Property-based tests
- **Built:** jqwik generators for balanced/unbalanced entries, P1–P3 on `requireBalanced` (10,000 tries
  each), a harness running random post/retry/reverse stories on real Postgres, and three properties
  (✍️ me): money is conserved, snapshot = replay after every op, the past never changes.
- **Learned:** an example test checks the cases I thought of; a property checks a rule over cases I didn't.
  Shrinking turns a huge random failure into the smallest one (Dr 1, Dr 1, Cr 1, Cr 1).
- **Learned:** jqwik found the long-overflow case and the "ALL currency" bug by itself.
- **Mistake:** my first snapshot property looped over an empty list, so it passed while checking nothing.
  Always break the code on purpose once to prove a test can fail.
- **Gotcha:** `SpringApplicationBuilder.properties()` has the lowest priority, so `application-local.yml`
  overrode the test DB URL. Command-line args win.
- **Gotcha:** surefire doesn't run `*Properties` classes by default; they had to be added to the includes.

## M4 — Payment events from Kafka
- **Built:** payment events in `common`, a Kafka consumer that posts one journal entry per event, retries + a
  dead-letter topic, per-merchant payables, refunds/chargebacks, a transactional outbox (`EntryPosted`), and a
  traffic simulator. `Fees.percentOf` (HALF_UP in basis points) ✍️ me.
- **Learned:** Kafka only orders messages within a partition, so the key must be the thing whose events need
  order: `paymentId`. `eventId` spreads load but lets a refund overtake its capture.
- **Learned:** at-least-once delivery + dedupe on `eventId` in the SAME transaction = exactly-once *effects*.
  Proved it by `kill -9`-ing the consumer twice during 1,000 events: every balance exact.
- **Learned:** permanent errors (unknown merchant, bad JSON) go to the DLT at once; retrying them only blocks the
  partition. Temporary errors (DB down) retry with backoff.
- **Learned:** the outbox fixes "DB committed but Kafka never heard": write the message in the same transaction,
  send it later. `FOR UPDATE SKIP LOCKED` lets several pollers share the work; without it they sent 2–4 copies.
- **Gotcha:** `(x + 5000) / 10000` rounding needs headroom above `x` and overflows near `Long.MAX_VALUE`;
  whole/remainder doesn't.
- **Gotcha:** two refunds at the same moment can both pass "refunded ≤ captured". An advisory lock per payment
  fixed it (without it: ₹1200 refunded on ₹1000 in 3 of 5 runs).
- **Decisions:** JSON events + a `version` field (no schema registry yet); the ledger owns pricing; the merchant
  bears refunds and we keep our fee; DLT classification (option B); outbox with SKIP LOCKED (option A).

## M5 — Bank settlement file ingestion
- **Built:** a fake HDFC settlement file generator (bank conventions ✍️ me) with a truth file of every injected
  problem, and a Spring Batch import in recon-service with an upload API.
- **Learned:** settlement is late (T+1, skipping weekends), batched (one UTR pays hundreds of transactions) and
  net of the bank's own fee. The bank truncates where we round HALF_UP, so amounts can differ by a paisa.
- **Learned:** Spring Batch chunks = N lines per transaction, and the reader's position is saved in the SAME
  transaction as the rows. A restart resumes from the last committed chunk instead of line 1.
- **Learned:** two layers against duplicates on restart: saved reader state (don't re-read) and
  UNIQUE (file_id, line_number) (ignore if re-read anyway). Turning off the first, the data was still identical.
- **Learned:** keep the raw line next to the parsed columns: it's the evidence, and lets us re-parse after a fix.
- **Gotcha:** a date parser must be STRICT, or "31-02-2026" quietly becomes 3 March.
- **Gotcha:** `clean verify` wipes `target/`, including generated demo files. A fixed seed regenerates them exactly.
- **For M6:** a payment with two partial refunds looks exactly like a duplicate row in the bank file (same
  payment, same type). Matching will need the amount, and an "ambiguous" outcome.
- **Decisions:** flat CSV with rupee decimals; generator reads the ledger's real postings; bad lines are skipped
  into a rejects table (option A); SHA-256 to refuse re-uploads before parsing anything.

## M6 — Matching v1: exact matching
- **Built:** recon's own copy of the internal side (consumes `ledger.entries`), recon runs as immutable records,
  a rule pipeline, the run API, and `ExactMatchRule` ✍️ me. The bank generator moved to a plain `bank-sim`
  module so recon's tests can produce real bank files.
- **Learned:** match on GROSS: the fee is the bank's deduction and gets its own check later. Matching on net
  would turn every fee rounding difference into a break.
- **Learned:** "same payment, same type" isn't a duplicate: two partial refunds of ₹300 are legit. Pair one-to-one
  by count (a queue per key, `poll()` so a txn can't be used twice); only a line whose key already matched and has
  no partner left is a DUPLICATE. `peek()` would match one txn to both lines.
- **Learned:** runs cover TRANSACTION dates, and any imported file counts. A delayed row is UNMATCHED_INTERNAL
  after the T+1 file and MATCHED once the late file arrives, in a NEW run; the old run stays as it was (history).
- **Learned:** a rule must account for every input exactly once; the service checks that after each rule instead
  of trusting it.
- **Gotcha:** reversals have a different Kafka key than their payment, so they can arrive before the entry they
  reverse. Stored in their own table, applied when loading.
- **Gotcha:** the live run showed 950 DUPLICATEs: the hand-broken file from M5 was a different SHA-256, so it was
  accepted, and 948 of its lines repeat file 1. Hash checks only catch byte-identical re-sends; recon catches the
  rest. Ops will need a way to void a wrong file.
- **Decisions:** consume `ledger.entries` rather than read the ledger DB (option A); runs by transaction date
  (option A); exact match key = (paymentId, type, gross).

## M7 — Matching v2: fuzzy and one-to-many
- **Built:** a messier pretend bank (mangled references, shifted dates, aggregated payouts), a ±1 day window
  with run ownership, confidence per match, `AmountDateRule` ✍️ me and `PayoutRule` ✍️ me, and the match rate
  per rule in the run summary.
- **Learned:** strictest rule first. A fuzzy rule running before exact can steal an item that had a perfect
  partner and turn one sure match into a wrong match plus a false break.
- **Learned:** a fuzzy match must be unambiguous BOTH ways: one candidate for the line, AND that txn wanted by one
  line only. First-come-first-served matched one txn to two lines; the service's exactly-once check caught it.
- **Learned:** the "date window" was mostly about WHICH rows a run loads, not the rule: shifted lines with our
  reference were never hard, they were just outside the period. Fix: load ±1 day on both sides, and give every
  result one owner run so nothing is reported twice.
- **Learned:** subset matching explodes. Bound it: group first (merchant, type, day), try the whole group (O(n)),
  then all-but-one (O(n)), then stop. Live, a payout missing 4 of 396 sales would need C(396,4) ≈ 10⁹ tries: the
  rule correctly gave it to a human instead of guessing.
- **Learned:** recon's `ledger_txns` is a projection of the topic. A new column (merchant) was filled by replaying
  `ledger.entries` into a fresh database with a new consumer group (see docs/ops.md).
- **Gotcha:** a truncated reference like `HDFC/261208/3F2A9C1B` still looks valid and decodes to the WRONG
  payment id. An unreadable reference is safer than a misread one.
- **Gotcha:** one-to-many broke the "every bank line out exactly once" check; rules now declare `oneToMany()`.
- **Decisions:** import undecodable references with a null payment id (option a); ±1 day window with ownership
  (a); strict Rule 2 with confidence 0.9 / 0.7 (a); merchant from the postings, rebuilt by replay (a).

## M8 — Breaks, adjustments & maker-checker
- **Built:** users and JWT roles, breaks as a work queue, an append-only audit log, adjustments with
  maker-checker that post to the ledger, the four-eyes rule ✍️ me and the role-matrix policy table ✍️ me.
- **Learned:** segregation of duties. Maker proposes, checker approves, admin runs the system but can't move
  money. No single person can both create and approve a money movement.
- **Learned:** enforce a rule where it can't be skipped. Four-eyes lives in the domain (any caller) AND as a DB
  CHECK (even raw SQL). The audit log is append-only by trigger, because the insider who could hide fraud is
  exactly the one with database access.
- **Learned:** check state before person. Approving an already-approved adjustment says 409 "is APPROVED", not a
  misleading 403 "four-eyes".
- **Learned:** never call another service inside a DB transaction. Commit the approval, then post with an
  Idempotency-Key; if the ledger is down, a scheduler retries, and the key means a retry can't post twice.
- **Learned:** a security policy is a table. Testing every endpoint × every role finds both holes (should be
  refused) and over-tightening (should get in); a coverage check stops a new endpoint shipping undeclared.
- **Gotcha:** login's wrong-password 401 looks like security's 401. Security's carries `WWW-Authenticate: Bearer`.
- **Gotcha:** an earlier test counted exactly 5 ledger accounts and broke when recon's accounts were added.
- **Open:** a posted write-off followed by a late bank payment needs a reversal flow.
- **Decisions:** a break per unmatched item (a); recon issues its own JWTs (a); post via the ledger's HTTP API
  with an Idempotency-Key (a); audit append-only by DB trigger (A); fixed adjustment type per break kind (a);
  role matrix as a table plus a coverage check (c).

## M9 — Ops dashboard (React + TypeScript)
- **Built:** a browser app for ops: login, recon runs, the break queue, break detail and approvals. All of it calls
  the APIs from M6–M8; the only backend change was a `breakId` filter on `GET /adjustments`.
- **Learned:** a frontend is just another HTTP client, like curl or MockMvc. No business rule moves into it.
- **Learned:** the UI is not a security boundary. Hiding the Approve button from carol is convenience; the server's
  403 from my four-eyes rule is the protection. A UI shouldn't offer a button that can only fail.
- **Learned:** React basics in Spring terms: a component is a function returning the screen, `useState` is a field
  with a setter that redraws, `useParams` is `@PathVariable`, `useSearchParams` is `@RequestParam`, routes are
  `@GetMapping`, `useQuery` reads (GET) with a cache, `useMutation` writes (POST).
- **Learned:** after a write, evict the cache (`invalidateQueries`, like `@CacheEvict`) or the screen keeps showing
  the old data even though the server saved the change.
- **Learned:** keeping the token in memory trades a re-login on refresh for safety from script theft. Clear the
  cache on log-out so the next user can't see the last one's data.
- **Gotcha:** JavaScript is case-sensitive and typos like `useserchparams` or `setParms` just don't exist; the
  TypeScript build (`npm run build`) catches them like `mvn compile` would.
- **Gotcha:** use `===` in JavaScript. `1 == "1"` is true because `==` converts types.
- **Decisions:** Vite (a), TanStack Query (a), token in memory (a), React Router (a), filters in the URL (a).

## M10 — AI break classifier (Spring AI + Ollama)
- **Built:** bank-sim breaks with a known cause, `EvidenceBuilder` (facts by code), `RulesClassifier`, `AiClassifier`
  (local qwen2.5:3b via Spring AI, JSON-schema output), an exam on 200 real breaks, and a "Likely cause" card on the
  break page.
- **Result:** rules 98.0%, AI 78.5%, me 10/10 on my batch. Numbers and confusion matrices are in `docs/eval/`.
- **Learned:** measure an AI before trusting it. You need an answer key (bank-sim's truth file), a balanced sample
  (40 of each cause, or the common cause hides the rare ones) and a confusion matrix, which shows *which* mistakes,
  not just how many.
- **Learned:** AI can be confidently wrong. The model said TIMING with confidence 1.00 on breaks posted at 14:02,
  after reading "before the cut-off". Its confidence number tells you nothing about whether it's right.
- **Learned:** code gathers facts, AI decides. Code did the arithmetic (fee gap) and the clock check (cut-off), so
  the AI never computes, it only chooses. Even then, a small model misread a plain sentence.
- **Learned:** when the rule can be written down, a plain `if` beats an LLM: more accurate, instant, free and
  explainable. An AI earns its place on messy input (free text, odd formats), not on facts code can check exactly.
- **Learned:** some mistakes can't be fixed by any classifier. A refund the bank lost and a refund it hasn't
  processed yet leave the same facts; only asking the bank tells them apart.
- **Learned:** AI only suggests. Show the rules first, the AI as a second opinion, warn when they disagree, and keep
  the human maker-checker for any money movement.
- **Gotcha:** a slow model plus a short HTTP timeout plus retries means minutes of silent waiting. Use a dedicated
  client with a long read timeout and only 2 attempts, and warm the model up first.
- **Gotcha:** `useQuery` runs as soon as the page opens; `enabled: false` waits for the button, and
  `staleTime: Infinity` stops it asking the slow model again when you switch tabs.
- **Decisions:** small local model, classify on demand, varied bank-sim breaks with truth (a, a, a); code gathers
  facts, AI decides, plus a rules baseline; strict TIMING rule plus step-by-step order; anyone who can read a break
  may ask (a); rules first, AI as a second opinion (a); suggestion on demand, nothing saved (a).

## M11 — Observability
- **Built:** one LGTM container (Grafana, Prometheus, Tempo, Loki); metrics and traces over OTLP from both services;
  business metrics; one trace per payment across ledger → Kafka → recon; Kafka lag and dead-letter counts; JSON
  logs; a Grafana dashboard kept in git.
- **Learned:** three tools for three questions. Metrics answer "how many / how fast over time", tracing answers
  "what happened to this one payment", and logs answer "what exactly was said".
- **Learned:** Spring measures HTTP, JVM, DB pool and Kafka by itself. Only I know what a match rate or an open
  break is, so business metrics are my code: a Counter only goes up, a Gauge is a reading taken now, a Timer is a
  stopwatch (count + total + max).
- **Learned:** put the stopwatch where every caller passes (the service), not in one entry point (the controller).
- **Learned:** a trace crosses services in a header (`traceparent`), but it dies wherever work is handed to another
  thread later. My outbox did exactly that, so the row now stores the trace id and the poller resumes it.
- **Learned:** PromQL basics. Average = `rate(sum) / rate(count)`. A counter's growth in a window is `increase()`,
  never its raw total. A 0..1 gauge times 100 gives a percentage.
- **Gotcha:** `increase()` needs two samples, so it shows 0 for a counter that jumped right after a restart. The
  dead-letter panel shows the total since start instead.
- **Gotcha:** a restarted Docker stopped LGTM, and the traces were silently lost. When there's no data, check the
  collector before the code.
- **Decisions:** LGTM all-in-one (c), business metrics first (a), Kafka observation (b), trace id stored in the outbox
  (b), finish with PromQL blanks by me (c).

## M12 — Performance
- **Built:** a 1M-transaction harness, phase timings in every recon run, one fix (and one reverted try), and a k6
  load test on the posting API. Numbers in `docs/performance.md`.
- **Result:** recon on 1M transactions went 82 s → ~35 s; the posting API handles ~500 payments/s with 0 errors.
- **Learned:** measure, fix the biggest cost, measure again. Matching (the clever code) was 5% of the time; writing 2M
  rows was 89%. The bottleneck is usually I/O, not the algorithm.
- **Learned:** a JDBC "batch" can still be one statement per row. One driver setting (`reWriteBatchedInserts`) packed
  them 128 at a time: 2.4× faster, no code change.
- **Learned:** after a fix the bottleneck moves. COPY only gave ~15% because Postgres's own per-row work (WAL, index,
  foreign keys) was now the limit. Keep an optimisation only if the measured gain beats the noise and is worth the code;
  otherwise revert it and write down why.
- **Learned:** know your noise. An unchanged step varied ~30% between runs, so a 15% "gain" proves nothing.
- **Learned:** a load test reads like a queue. Flat throughput while latency grows with users (Little's law:
  users = throughput × latency) means requests wait in line, here for the shared hot rows every payment updates.
- **Learned:** p95/p99 matter more than the average: they're what the unluckiest customers feel.
- **Decisions:** bulk-load recon + a separate pipeline test (c); phase timings then profiler (c); first fix the driver
  setting (a); revert COPY; k6 with a realistic mix (1a 2b).

## M13 — Kubernetes & CI/CD
- **Built:** a multi-stage Dockerfile, a Helm chart, a kind cluster config, and a GitHub Actions pipeline that tests
  everything, deploys it into a throwaway Kubernetes cluster, and proves it heals itself.
- **Learned:** multi-stage builds keep the JDK and Maven out of the image; layers put rarely-changing libraries first
  so a code change only rebuilds a small layer.
- **Learned:** Kubernetes is declarative. I say "1 copy"; the Deployment keeps making it true (CI kills the pod
  and waits for the replacement).
- **Learned:** liveness ≠ readiness. Liveness failing restarts the pod, so it must not depend on the database;
  readiness failing only stops traffic. Wrong choice = a DB blip restarts every pod at once.
- **Learned:** `runAsNonRoot` needs a NUMERIC user: Kubernetes can't verify that a name isn't root. The pod refused
  to start until `USER app` became `USER 10001`.
- **Learned:** "ready" isn't "reachable" yet: the first smoke test hit the NodePort before its route existed.
  Retry briefly instead of sleeping a fixed time.
- **Learned:** secrets never get defaults in the chart (`required`), and the CA for this sandbox's proxy is a build
  secret, never baked into an image. `keytool` imports only the first certificate of a bundle.
- **Decisions:** multi-stage Dockerfile (1a), kind (2a), readiness includes the DB (1b), Postgres and Kafka outside
  the cluster (2b).

## M14 — Ship it
- **Built:** the README, the whole app in containers with one command, a demo-data script, and a demo GIF.
- **Learned:** a README is read in 30 seconds: what it does and why it's hard, then the numbers, then setup.
- **Learned:** test "clone and run" on an EMPTY database. It found that a non-root container couldn't write uploaded
  files; my old data and the Helm setup had hidden it.
- **Learned:** using the app as a user finds bugs that tests don't: "Unassign" quietly assigned the break to me, because
  the backend reads a missing id as "I'll take it". Removed the button.
- **Decisions:** Mermaid (1a), screenshots plus a GIF (2a), everything in containers (3b), what and why first (4b).
