# ADR 0001: How balance snapshots stay correct under concurrent postings

- **Status:** Proposed  <!-- change to "Accepted" when you're done -->
- **Date:** 2026-12-05
- **Author:** Puneet Jeswani

## Context
<!-- ✍️ YOURS. 3–5 sentences. What problem are we solving?
     - Why are we adding an account_balances table at all? (hint: SUM over millions of postings)
     - What goes wrong if two postings update the same balance row at the same time? (your Q3: 1250 vs 1050)
     - Which accounts are "hot", and why does that matter? -->

## Options considered
<!-- ✍️ YOURS. For each option, one line on how it works, then one pro and one con IN YOUR WORDS.

### A. Atomic UPDATE (balance = balance + delta)
### B. Pessimistic lock (SELECT ... FOR UPDATE)
### C. Optimistic lock (version column + retry)
### D. Periodic snapshot + SUM of newer postings
-->

## Decision
<!-- ✍️ YOURS. "We will use ___ because ___." Refer to pg_fees / hot accounts. -->

## Consequences
<!-- ✍️ YOURS.
     - What do we give up? (every option costs something)
     - Deadlocks: an entry touches 2+ accounts. How do we stop two entries from locking them in opposite orders?
     - What will the 500-thread test prove?
     - What would make us revisit this decision? -->
