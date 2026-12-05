# ADR 0001: How balance snapshots stay correct under concurrent postings

- **Status:** Accepted
- **Date:** 2026-12-05
- **Author:** Puneet Jeswani

## Context
In M1 an account's balance is computed on every read as `SUM` over all its postings. That is always
correct, but it gets slower as postings grow: an account like `merchant_payable` will have millions of
rows. So M2 adds an `account_balances` table with one row per account holding its current balance,
updated on every posting.

Updating that row is read → add → write. If two postings do this at the same time, one overwrites the
other: with a balance of ₹1000, +₹200 and +₹50 can end at ₹1050 or ₹1200 instead of ₹1250 (a **lost
update**). The snapshot would then disagree with the postings, and the books would be wrong.

Some accounts are **hot**: `pg_fees`, `gst_payable` and `bank_settlement_clearing` are touched by almost
every payment, so many transactions compete for the same row at the same moment.

## Options considered

### A. Atomic UPDATE: `SET balance = balance + :delta`
Postgres reads, adds and writes in one statement while holding the row lock.
- **Pro:** never loses an update and needs no retry code; concurrent writers simply queue.
- **Con:** writers to a hot row still go one at a time, for as long as each holds the lock.

### B. Pessimistic lock: `SELECT ... FOR UPDATE`, compute in Java, then `UPDATE`
- **Pro:** correct, and lets Java inspect the balance before deciding.
- **Con:** more code, and the row stays locked during the Java round-trip as well.

### C. Optimistic lock: version column, retry on conflict
- **Pro:** no locks held while reading; good when conflicts are rare.
- **Con:** on a hot account almost everyone loses the race and retries. 5 simultaneous payments cost
  5 + 4 + 3 + 2 + 1 = 15 attempts, and 500 cost 125,250. It gets worse exactly when the system is busiest.

### D. Periodic snapshot + `SUM` of newer postings
- **Pro:** no contention on a balance row at all.
- **Con:** more complex reads and a background job to maintain snapshots. More than we need today.

## Decision
We use **option A, atomic `UPDATE ... SET balance = balance + :delta`**, inside the same transaction
that inserts the entry and its postings.

We chose it over C because hot accounts like `pg_fees` would make optimistic locking retry
again and again under load. A never retries: Postgres queues the writers and each one adds to the
latest committed value.

Rules that come with it:
1. **Net per account first.** Add up an entry's postings per account into one signed delta (DEBIT +,
   CREDIT −), so each account gets exactly one `UPDATE` per entry. Two credits of 500 and 300 to
   `merchant_payable` become a single −800 delta.
2. **Lock in a fixed order: sorted by account id.** If entry X locked `bank` then `merchant` while entry Y
   locked `merchant` then `bank`, each would wait for the other forever (a **deadlock**). If every entry
   locks in ascending id order, two entries can never hold each other's next row.
3. **Update balances last, right before COMMIT.** The lock is held until the transaction commits, so the
   balance UPDATEs come after the idempotency key, the entry and the postings. Hot rows are then locked
   only for the final moment of the transaction.

## Consequences
- **What we give up:** writes to the same hot account are serialized. Throughput on `pg_fees` is
  limited by how fast one row can be updated and committed, one transaction at a time.
- **The snapshot is a cache of the postings, not the source of truth.** Postings remain the record. A
  check that `account_balances.balance` equals the `SUM` over postings must always hold, and the tests
  verify it.
- **Proof:** a Testcontainers test posts from 500 concurrent threads to the same account. The final
  balance must be exact, and the snapshot must equal the `SUM` of postings, 10 runs in a row.
- **When to revisit:** if load testing (M12) shows the hot-row queue is the bottleneck, move hot
  accounts to option D, or split them into several bucket accounts (`pg_fees_0..9`) summed on read.
