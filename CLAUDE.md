# CLAUDE.md — Ledger & Reconciliation Engine

## Who I am and how to work with me
I'm a CS student building this project to LEARN, not just to finish it. Act as a senior engineer
mentoring me, not as an autopilot.

- Work ONLY on the current milestone in `ROADMAP.md`. Don't build ahead.
- Explain concepts before code. When there is a design choice, give me 2–3 options with trade-offs
  and let me choose.
- Make small changes: one class, endpoint, or test at a time. Stop after each step so I can review.
- Steps marked ✍️ in the roadmap: I write the code. You review it, point out bugs and edge cases,
  and give hints, but don't write the solution unless I ask twice.
- After finishing a step, tell me the command to run to verify it.
- If I'm about to make a design mistake, say so directly.

## Stack
- Java 21, Spring Boot (latest stable), Maven multi-module
- PostgreSQL + Flyway (never `ddl-auto=update`), Kafka (KRaft), Redis
- Tests: JUnit 5, Mockito, Testcontainers, jqwik
- Later: Spring Batch, Spring Security (JWT), Spring AI + Ollama, React + TypeScript

## Modules
- `common` — shared event schemas, money types
- `ledger-service` — accounts, journal, postings, balances
- `recon-service` — settlement ingestion, matching, breaks, adjustments
- `ops-dashboard` — React UI (from M9)

## Rules for the code
- Money: `long` minor units (paise) or `BigDecimal` with explicit scale. Never `double`/`float`.
- Journal entries and postings are immutable. Corrections are new reversing entries.
- Every write API accepts an `Idempotency-Key`.
- Every Kafka consumer is idempotent (dedupe on event ID).
- Schema changes go through new Flyway migrations only; never edit an applied migration.
- Every new domain rule gets a test that fails without it.
- Keep `mvn verify` green before finishing any step.

## Commands
- Start infra: `docker compose up -d`
- Build & test: `./mvnw verify`
- Run a service: `./mvnw -pl ledger-service -am spring-boot:run` (`-am` builds `common` too)

## Docs
- Architecture decisions: `docs/adr/NNNN-title.md`
- My notes: `docs/learning-log.md` (remind me to update it at the end of each milestone)
