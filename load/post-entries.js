// M12: load test for the ledger's posting API (POST /entries).
//
// A realistic mix: every request is one card payment captured for ONE of 50 merchants (spread out), but every payment
// also touches the platform's shared accounts (bank clearing, pg_fees, gst_payable). Those 3 are hot by design:
// every real payment hits them, so they are where requests queue for the same row lock (see ADR 0001).
//
//   docker compose exec -T postgres psql -U postgres -d ledger < load/seed-merchants.sql     (once)
//   docker run --rm --network host -v "$PWD/load:/load" grafana/k6 run /load/post-entries.js
//
// Options: -e VUS=50 -e DURATION=60s -e BASE=http://localhost:8081 -e MERCHANTS=50 (MERCHANTS=1: worst case)
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE || 'http://localhost:8081';
const VUS = Number(__ENV.VUS || 50);
const MERCHANTS = Number(__ENV.MERCHANTS || 50);

export const options = {
  scenarios: {
    payments: {
      executor: 'ramping-vus',
      stages: [
        { duration: '10s', target: VUS },               // ramp up
        { duration: __ENV.DURATION || '60s', target: VUS },  // hold
        { duration: '5s', target: 0 },
      ],
    },
  },
  // the test FAILS if these are broken: our service-level objectives
  thresholds: {
    http_req_failed: ['rate<0.01'],                    // under 1% errors
    'http_req_duration{name:post_entry}': ['p(95)<500', 'p(99)<1000'],
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function accountId(code) {
  const r = http.get(`${BASE}/accounts?code=${encodeURIComponent(code)}`);
  if (r.status !== 200) throw new Error(`no account ${code}: ${r.status}`);
  return r.json('id');
}

// runs once: look up account ids so each request doesn't
export function setup() {
  const merchants = [];
  for (let n = 1; n <= MERCHANTS; n++) merchants.push(accountId(`merchant_payable:m_load_${n}:INR`));
  return {
    bank: accountId('bank_settlement_clearing'),
    fees: accountId('pg_fees'),
    gst: accountId('gst_payable'),
    merchants,
  };
}

export default function (a) {
  const amount = 10000 + Math.floor(Math.random() * 2000000);   // ₹100 – ₹20,100 in paise
  const fee = Math.floor(amount * 0.02);
  const gst = Math.floor(fee * 0.18);
  const merchant = a.merchants[Math.floor(Math.random() * a.merchants.length)];
  const body = JSON.stringify({
    description: 'load test capture',
    reference: `pay_load_${__VU}_${__ITER}`,
    postings: [
      { accountId: a.bank, direction: 'DEBIT', amount: amount, currency: 'INR' },
      { accountId: merchant, direction: 'CREDIT', amount: amount - fee - gst, currency: 'INR' },
      { accountId: a.fees, direction: 'CREDIT', amount: fee, currency: 'INR' },
      { accountId: a.gst, direction: 'CREDIT', amount: gst, currency: 'INR' },
    ],
  });
  const r = http.post(`${BASE}/entries`, body, {
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': `load-${__VU}-${__ITER}-${Date.now()}` },
    tags: { name: 'post_entry' },
  });
  check(r, { 'created (201)': (res) => res.status === 201 });
}
