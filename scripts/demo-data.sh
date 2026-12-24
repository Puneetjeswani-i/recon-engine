#!/usr/bin/env bash
# Fills a running app (docker compose --profile app up -d --build) with one day of demo data, through the real pipeline:
#   simulator → Kafka → ledger → outbox → Kafka → recon,  then a messy bank file is uploaded and a recon run starts.
set -euo pipefail
cd "$(dirname "$0")/.."

API=${API:-http://localhost:8080/api}
COUNT=${COUNT:-1000}
DAY=$(TZ=Asia/Kolkata date +%F)          # business dates are Indian dates
FILE=$(mktemp -d)/hdfc-$DAY.csv
sql() { docker compose exec -T postgres psql -U postgres -d "$1" -Atc "$2"; }

echo "1/4 waiting for the app"
for _ in $(seq 60); do curl -sf "$API/actuator/health/readiness" >/dev/null && break; sleep 2; done
curl -sf "$API/actuator/health/readiness" >/dev/null || { echo "the app is not ready at $API"; exit 1; }

echo "2/4 sending $COUNT payments through Kafka"
docker compose --profile demo run --rm -T simulator --sim.count="$COUNT" --sim.rate=200 >/dev/null
# done when the ledger's outbox is empty and recon's copy has stopped growing
last=-1
for _ in $(seq 60); do
  sleep 3
  now=$(sql recon "SELECT count(*) FROM ledger_txns")
  [ "$now" -gt 0 ] && [ "$now" = "$last" ] && [ "$(sql ledger "SELECT count(*) FROM outbox WHERE sent_at IS NULL")" = 0 ] && break
  last=$now
done

echo "3/4 the bank writes its settlement file (with missing, duplicate and mangled lines)"
docker compose --profile demo run --rm -T --entrypoint sh simulator -c \
  "java -cp 'BOOT-INF/classes:BOOT-INF/lib/*' com.recon.simulator.bank.BankFileCli $DAY $DAY /tmp/f.csv 42 >&2 && cat /tmp/f.csv" > "$FILE"

echo "4/4 uploading it and running recon for $DAY"
TOKEN=$(curl -sf "$API/auth/login" -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"alice-password"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
curl -sf "$API/settlement-files" -H "Authorization: Bearer $TOKEN" -F "file=@$FILE;type=text/csv"; echo
curl -sf "$API/recon-runs" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"from\":\"$DAY\",\"to\":\"$DAY\"}"; echo
echo "done: open http://localhost:8080 (alice / alice-password proposes, bob / bob-password approves)"
