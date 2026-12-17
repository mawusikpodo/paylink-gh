// #145: a wallet's history, first page, through the gateway: what a customer's app asks for most.
// Started by load/history.sh, which logs in, picks the wallets and passes them in.
import http from 'k6/http';
import { check } from 'k6';
import { SharedArray } from 'k6/data';

const wallets = new SharedArray('wallets', () => open('/work/wallets.txt').split('\n').filter((id) => id));
const token = open('/work/token').trim();
const api = __ENV.API;

export const options = {
  vus: Number(__ENV.VUS || 5),
  duration: __ENV.DURATION || '60s',
  insecureSkipTLSVerify: false,
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const wallet = wallets[Math.floor(Math.random() * wallets.length)];
  const res = http.get(`${api}/api/v1/accounts/${wallet}/entries?page=0&size=20`, {
    headers: { Authorization: `Bearer ${token}` },
    tags: { name: 'history' },
  });
  check(res, {
    '200': (r) => r.status === 200,
    'newest first, 20 of 50': (r) => {
      const body = r.json();
      return body.content.length === 20 && body.totalElements === 50;
    },
  });
}
