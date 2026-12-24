# recon-engine

[![CI](https://github.com/Puneetjeswani-i/recon-engine/actions/workflows/ci.yml/badge.svg)](https://github.com/Puneetjeswani-i/recon-engine/actions/workflows/ci.yml)

**A payment company's books, and the engine that checks every rupee in them against the bank.** The hard part is staying
exactly right when messages arrive twice, services crash halfway, hundreds of payments hit the same account at once,
and the bank's file is late, duplicated or unreadable.

| | Measured result |
|---|---|
| Reconcile **1,000,000** transactions | **82 s → ~35 s** (2.4×), after finding that 89% of the time was database writes |
| Posting API under load (k6) | **~440–520 payments/s**, p95 178 ms at 50 users, **0 errors**, books still balanced |
| Break classifier, 200 labelled breaks | plain rules **98%**, local LLM **78.5%**, so the AI only gives a second opinion |

Measured on one 4-CPU machine: [performance](docs/performance.md) · [AI evaluation](docs/eval/README.md).

![Alice proposes a write-off for a payment the bank never paid; Bob approves it](docs/screenshots/m14-demo.gif)

## Run it

Needs only Docker.

```bash
git clone https://github.com/Puneetjeswani-i/recon-engine && cd recon-engine
docker compose --profile app up -d --build     # the first build takes a few minutes
./scripts/demo-data.sh                         # a day of payments, a messy bank file, and a recon run
```

Open <http://localhost:8080>. `alice` / `alice-password` proposes fixes, `bob` / `bob-password` approves them. These are
demo users with a demo secret, for local use only.

## How it works

```mermaid
flowchart LR
    P[Payment events] -->|Kafka| L[ledger-service<br/>double-entry journal]
    L --- LDB[(ledger DB)]
    L -->|transactional outbox → Kafka| R[recon-service<br/>matching, breaks, approvals]
    B[Bank settlement CSV] -->|Spring Batch| R
    R --- RDB[(recon DB)]
    UI[React ops dashboard] -->|JWT| R
    R -->|approved fix, Idempotency-Key| L
    R -.->|second opinion| AI[Ollama<br/>local LLM]
    L & R -.->|metrics, traces| G[Grafana LGTM]
```

1. **Ledger.** Each payment becomes one balanced journal entry (debits = credits, in paise). Entries are never edited;
   a mistake is fixed by a reversing entry, and database triggers block UPDATE and DELETE.
2. **Reconciliation.** Three rules, strictest first: exact reference, then amount and date, then one payout line for many
   payments. An ambiguous match is left for a person, never guessed.
3. **Breaks.** Whatever didn't match becomes a work item. A *maker* proposes a fix and a *different* person, the
   *checker*, approves it; only then does money move in the ledger. Every step is in an append-only audit log.

## Design decisions

| Problem | Choice | Why |
|---|---|---|
| Same request or event arrives twice | Idempotency key / event id stored **in the same transaction** as the entry | At-least-once delivery becomes an exactly-once effect |
| Hot accounts (every payment touches `pg_fees`) | Atomic `UPDATE … + delta`, locked in account-id order | No lost updates, no retry storms, no deadlocks ([ADR 0001](docs/adr/0001-locking.md)) |
| "Saved" but never announced | Transactional outbox | One commit covers both |
| Import crashes halfway | Spring Batch checkpoint + `UNIQUE(file_id, line_number)` | Resumes without duplicates |
| One person moving money alone | Four-eyes rule in the domain **and** a database CHECK | A bug in one layer doesn't break the rule |
| Ledger is down when a fix is approved | Commit first, then call with an idempotency key; a scheduler retries | No HTTP call inside a database transaction |

## Tests

`./mvnw verify` runs unit, property-based (jqwik) and integration tests on real Postgres and Kafka (Testcontainers),
including a 500-thread test on one account and a crash-and-restart test of the import.
[CI](.github/workflows/ci.yml) also lints and builds the dashboard, deploys both services with Helm into a throwaway
Kubernetes cluster, and kills a pod to check that it recovers.

## Known limits

- One hot row per shared account caps posting at ~500/s here. The next step would be to split that row
  ([details](docs/performance.md)).
- Runs in Docker and in CI's Kubernetes cluster; it has not been deployed to a cloud. The payments and bank files are
  simulated.
- `ledger-service` has no login of its own; it relies on being reachable only from inside the network. The next step
  would be a service token between recon and the ledger.
- Only one bank format (HDFC-style CSV) and only INR.

## Layout

| Module | Purpose |
|---|---|
| `common` | event schemas |
| `ledger-service` (:8081) | accounts, journal, balances, outbox |
| `recon-service` (:8082) | bank files, matching, breaks, approvals, users |
| `ops-dashboard` (:8080) | React + TypeScript UI |
| `bank-sim`, `simulator` | fake bank files and payment traffic |
| `k8s`, `docker`, `load` | Helm chart, images, k6 load test |

**Develop** (JDK 21, Node 22): `docker compose up -d`, then `./mvnw -pl ledger-service -am spring-boot:run`, the same for
`recon-service`, and `npm run dev` in `ops-dashboard`. Grafana is on :3000.

More: [milestones](ROADMAP.md) · [what I learned](docs/learning-log.md) · [revision notes](docs/revision-notes.md)
