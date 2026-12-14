// #59: 50 customers sending a mix of wallet, MoMo and bank transfers for 10 minutes, each retried like a
// phone on a bad network. Run by load/run.sh, which prepares the wallets and measures the result.
import http from 'k6/http';
import { sleep } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

const setup = JSON.parse(open(__ENV.SETUP_FILE));
const RUN = setup.run;
const SEED = parseInt(__ENV.SEED || '59', 10);
const TRANSFERS = __ENV.TRANSFER_URL || 'http://localhost:8082/transfers';

// A phone gives up on a request after 3 s and tries again, up to 4 times, waiting 1, 2 and 4 s.
const CLIENT_TIMEOUT = '3s';
const MAX_ATTEMPTS = 4;

const intents = new Counter('intents');
const accepted = new Counter('intents_accepted');
const refused = new Counter('intents_refused');
const gaveUp = new Counter('intents_gave_up');
const attempts = new Counter('attempts');
const clientRetries = new Counter('client_retries');

export const options = {
  scenarios: {
    transfers: { executor: 'constant-vus', vus: parseInt(__ENV.VUS || '50', 10), duration: __ENV.DURATION || '10m' },
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

// The same seed gives every virtual user the same sequence of transfers in both runs.
function mulberry32(seed) {
  let a = seed >>> 0;
  return function () {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function uuid(random) {
  const hex = [];
  for (let i = 0; i < 16; i++) hex.push(Math.floor(random() * 256));
  hex[6] = (hex[6] & 0x0f) | 0x40;
  hex[8] = (hex[8] & 0x3f) | 0x80;
  const h = hex.map((b) => b.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

let random;

export default function () {
  const vu = exec.vu.idInTest;
  if (!random) random = mulberry32(SEED * 1000 + vu);
  const wallets = setup.wallets;
  const me = wallets[(vu - 1) % wallets.length];
  const intent = `${RUN}-${vu}-${exec.vu.iterationInScenario}`;
  const amount = (1 + Math.floor(random() * 4900) / 100).toFixed(2);
  const kind = random();
  let body;
  if (kind < 0.4) {
    const other = wallets[(vu + Math.floor(random() * (wallets.length - 1))) % wallets.length];
    body = { type: 'WALLET', sourceAccountId: me.id, destinationAccountId: other.id };
  } else if (kind < 0.75) {
    const phone = '+23324' + String(Math.floor(random() * 10000000)).padStart(7, '0');
    body = { type: 'MOMO', sourceAccountId: me.id, destinationPhone: phone };
  } else {
    const account = setup.bankAccounts[Math.floor(random() * setup.bankAccounts.length)];
    body = { type: 'BANK', sourceAccountId: me.id, destinationBankCode: account.bankCode,
      destinationAccountNumber: account.number };
  }
  body.amount = amount;
  body.narration = `load ${intent}`;
  const key = uuid(random); // one key per intent, sent on every attempt
  const params = {
    timeout: CLIENT_TIMEOUT,
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${me.token}`, 'Idempotency-Key': key },
    tags: { type: body.type },
  };

  intents.add(1, { type: body.type });
  for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
    attempts.add(1, { type: body.type });
    const res = http.post(TRANSFERS, JSON.stringify(body), params);
    if (res.status === 201 || res.status === 202) {
      accepted.add(1, { type: body.type });
      break;
    }
    // 409: the first attempt still holds the key. 0: no answer in time. 5xx: try again.
    const retry = res.status === 0 || res.status === 409 || res.status >= 500;
    if (!retry) {
      refused.add(1, { type: body.type, status: String(res.status) });
      break;
    }
    if (attempt === MAX_ATTEMPTS) {
      gaveUp.add(1, { type: body.type });
      break;
    }
    clientRetries.add(1, { type: body.type });
    sleep(Math.pow(2, attempt - 1));
  }
  sleep(0.5 + random());
}
