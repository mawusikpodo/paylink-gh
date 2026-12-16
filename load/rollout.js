// #125: steady traffic through the gateway while load/rollout.sh rolls the services behind it.
// Nothing is retried: any request that does not get its expected answer counts as dropped.
import http from 'k6/http';
import { sleep } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

const setup = JSON.parse(open(__ENV.SETUP_FILE));
const GATEWAY = __ENV.GATEWAY || 'http://localhost:8080';

const dropped = new Counter('dropped');          // a 5xx, a connection error or a timeout
const rateLimited = new Counter('rate_limited'); // 429: the gateway's own answer, not a drop

export const options = {
  scenarios: {
    customers: { executor: 'constant-vus', vus: setup.wallets.length, duration: __ENV.DURATION || '4m' },
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: { dropped: ['count==0'] },
};

function record(res, expected, what) {
  if (res.status === expected) return;
  if (res.status === 429) { rateLimited.add(1); return; }
  dropped.add(1, { what, status: String(res.status) });
  console.warn(`${new Date().toISOString()} dropped ${what}: ${res.status} ${res.error || ''}`);
}

export default function () {
  const vu = exec.vu.idInTest;
  const wallets = setup.wallets;
  const me = wallets[vu - 1];
  const auth = { Authorization: `Bearer ${me.token}` };
  // Each customer: a balance read every second; a GHS 1.00 wallet transfer every 8th second
  // (7 a minute, under the gateway's 10).
  const read = http.get(`${GATEWAY}/api/v1/accounts/${me.id}/balance`, { headers: auth, timeout: '10s', tags: { what: 'balance' } });
  record(read, 200, 'balance');
  if (exec.vu.iterationInScenario % 8 === 0) {
    const other = wallets[vu % wallets.length];
    const res = http.post(`${GATEWAY}/api/v1/transfers`,
      JSON.stringify({ type: 'WALLET', sourceAccountId: me.id, destinationAccountId: other.id,
                       amount: '1.00', narration: `rollout ${setup.run}` }),
      { headers: { ...auth, 'Content-Type': 'application/json', 'Idempotency-Key': crypto.randomUUID() },
        timeout: '10s', tags: { what: 'transfer' } });
    record(res, 201, 'transfer');
  }
  sleep(1);
}
