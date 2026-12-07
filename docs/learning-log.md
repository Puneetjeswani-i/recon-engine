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
