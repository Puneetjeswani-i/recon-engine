# recon-engine

A double-entry ledger and settlement reconciliation engine, built milestone by milestone. See [ROADMAP.md](ROADMAP.md).

## Modules

| Module           | Port | Database | Purpose                                              |
|------------------|------|----------|------------------------------------------------------|
| `common`         | –    | –        | Shared event schemas and money types                 |
| `ledger-service` | 8081 | `ledger` | Accounts, journal entries, postings, balances        |
| `recon-service`  | 8082 | `recon`  | Settlement ingestion, matching, breaks, adjustments  |

## Run locally

Needs JDK 21 and Docker. Maven comes from the wrapper (`./mvnw`).

```bash
docker compose up -d                     # Postgres :5432, Kafka :9092, Redis :6379, Kafka UI :8090
./mvnw verify                            # build + tests (Testcontainers starts its own Postgres)
./mvnw -pl ledger-service -am spring-boot:run   # -am = also build common, which it depends on
./mvnw -pl recon-service -am spring-boot:run
curl localhost:8081/actuator/health
```

## Profiles

- `local` (default): connects to docker-compose on localhost and shows health details.
- `prod`: reads `DB_URL`, `DB_USERNAME` and `DB_PASSWORD` from the environment and hides health details.
