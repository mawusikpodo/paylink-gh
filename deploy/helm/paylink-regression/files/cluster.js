// The regression Job's helper (#132, docs/design/regression-deployed.md), on the newman image's own
// Node (16: no fetch, so https). Talks to the Kubernetes API as the Job's ServiceAccount.
//
//   node cluster.js wait          until every Deployment runs the expected tags, rolled out
//   node cluster.js otp <port>    GET /signups/<id> -> {"code": ...} from onboarding-service's log
//   node cluster.js ca <url> <file>   a CA's root (Pebble's, on k3d), which serves it on its own cert
//   node cluster.js environment <file>   newman's environment, from this pod's variables (private)
//   node cluster.js report <junit.xml> <newman exit code>   a commit status in GitHub, if a token
"use strict";
const fs = require("fs");
const http = require("http");
const https = require("https");

const SA = "/var/run/secrets/kubernetes.io/serviceaccount";
const NS = process.env.NAMESPACE || "paylink";
const log = (...a) => console.log(`[${new Date().toISOString().slice(11, 19)}]`, ...a);

function request(url, { method = "GET", headers = {}, body, ca, insecure } = {}) {
  return new Promise((resolve, reject) => {
    const req = https.request(url, { method, headers, ca, rejectUnauthorized: !insecure, timeout: 30000 }, (res) => {
      const chunks = [];
      res.on("data", (c) => chunks.push(c));
      res.on("end", () => resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString() }));
    });
    req.on("timeout", () => req.destroy(new Error(`timeout: ${url}`)));
    req.on("error", reject);
    if (body) req.write(body);
    req.end();
  });
}

async function kube(path) {
  const res = await request(`https://kubernetes.default.svc${path}`, {
    headers: { Authorization: `Bearer ${fs.readFileSync(`${SA}/token`, "utf8")}` },
    ca: fs.readFileSync(`${SA}/ca.crt`),
  });
  if (res.status !== 200) throw new Error(`${path}: ${res.status} ${res.body.slice(0, 200)}`);
  return path.includes("/log") ? res.body : JSON.parse(res.body);
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// Every app at its expected tag, all its pods updated and available: what Argo CD synced, running.
async function wait() {
  const expected = JSON.parse(fs.readFileSync("/expected/imageTags.json", "utf8"));
  const deadline = Date.now() + Number(process.env.WAIT_MINUTES || 20) * 60000;
  let last = "";
  for (;;) {
    const deps = (await kube(`/apis/apps/v1/namespaces/${NS}/deployments`)).items;
    const waiting = Object.entries(expected).filter(([app, tag]) => {
      const d = deps.find((x) => x.metadata.name === app);
      if (!d) return true;
      const s = d.status || {};
      const image = d.spec.template.spec.containers[0].image;
      return !image.endsWith(`:${tag}`) || (s.observedGeneration || 0) < d.metadata.generation
        || (s.updatedReplicas || 0) < d.spec.replicas || (s.availableReplicas || 0) < d.spec.replicas
        || (s.replicas || 0) > d.spec.replicas;
    }).map(([app]) => app);
    if (waiting.length === 0) return log(`All ${Object.keys(expected).length} apps run their expected tags`);
    const now = waiting.join(", ");
    if (now !== last) log(`Waiting for ${now}`);
    last = now;
    if (Date.now() > deadline) throw new Error(`Not rolled out in time: ${now}`);
    await sleep(10000);
  }
}

// Like regression/otp-reader.py, from the Kubernetes API: the latest code logged for that sign-up.
function otp(port) {
  const path = /^\/signups\/([0-9a-f-]{36})$/;
  http.createServer(async (req, res) => {
    const m = path.exec(req.url);
    let code = null;
    try {
      if (m) {
        const line = new RegExp(`One-time code for sign-up ${m[1]}: ([0-9]{6})`, "g");
        const pods = (await kube(`/api/v1/namespaces/${NS}/pods?labelSelector=app.kubernetes.io%2Fname%3Donboarding-service`)).items;
        for (const p of pods) {
          const text = await kube(`/api/v1/namespaces/${NS}/pods/${p.metadata.name}/log?sinceSeconds=3600`);
          for (const found of text.matchAll(line)) code = found[1];
        }
      }
    } catch (e) {
      log(`otp: ${e.message}`);
    }
    const body = JSON.stringify(code ? { code } : { error: "no code logged" });
    res.writeHead(code ? 200 : 404, { "Content-Type": "application/json" });
    res.end(body);
  }).listen(Number(port), "127.0.0.1", () => log(`One-time codes on 127.0.0.1:${port}`));
}

async function ca(url, file) {
  for (let i = 0; ; i++) {
    try {
      const res = await request(url, { insecure: true });
      if (res.status === 200 && res.body.includes("BEGIN CERTIFICATE")) {
        fs.writeFileSync(file, res.body);
        return log(`CA from ${url}`);
      }
      throw new Error(`${res.status}`);
    } catch (e) {
      if (i >= 30) throw new Error(`No CA from ${url}: ${e.message}`);
      await sleep(2000);
    }
  }
}

// The same keys as regression/run.sh's environment.json. Written readable by this user only.
function environment(file) {
  const v = (k) => { if (!process.env[k]) throw new Error(`No ${k}`); return process.env[k]; };
  const values = {
    gateway: v("GATEWAY_URL"), auth: v("AUTH_URL"), accountService: v("ACCOUNT_SERVICE_URL"),
    otpReader: v("OTP_READER_URL"), adminUsername: v("ADMIN_USERNAME"), adminPassword: v("ADMIN_PASSWORD"),
    ledgerClient: "transfer-service", ledgerSecret: v("LEDGER_CLIENT_SECRET"),
    partnerClient: "demo-partner", partnerSecret: v("PARTNER_CLIENT_SECRET"),
  };
  fs.writeFileSync(file, JSON.stringify({
    name: `${v("ENVIRONMENT")} (in-cluster), ${v("SOURCE_COMMIT").slice(0, 7)}`,
    values: Object.entries(values).map(([key, value]) => ({ key, value })),
  }), { mode: 0o600 });
}

// The result on the deployed commit: regression/<environment>, success or failure, with the counts.
async function report(junitFile, exitCode) {
  let counts = "no report";
  try {
    const x = fs.readFileSync(junitFile, "utf8");
    const attr = (n) => Number((x.match(new RegExp(`<testsuites[^>]*\\b${n}="(\\d+)"`)) || [])[1] || 0);
    counts = `${attr("tests")} checks, ${attr("failures") + attr("errors")} failed`;
  } catch (e) { /* newman stopped before writing it */ }
  const ok = exitCode === "0";
  const env = process.env.ENVIRONMENT;
  log(`Result on ${env}: ${ok ? "passed" : "FAILED"} (${counts}), commit ${process.env.SOURCE_COMMIT}`);
  if (!process.env.GITHUB_TOKEN) return log("No GitHub token (Secret paylink-regression-github): not reported");
  const res = await request(`https://api.github.com/repos/${process.env.GITHUB_REPOSITORY}/statuses/${process.env.SOURCE_COMMIT}`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${process.env.GITHUB_TOKEN}`,
      Accept: "application/vnd.github+json",
      "User-Agent": "paylink-regression",
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      state: ok ? "success" : "failure",
      context: `regression/${env}`,
      description: `${ok ? "Passed" : "Failed"} on ${env}: ${counts}`.slice(0, 140),
    }),
  });
  if (res.status !== 201) throw new Error(`GitHub said ${res.status}: ${res.body.slice(0, 200)}`);
  log(`Reported to GitHub as regression/${env}`);
}

const [cmd, ...args] = process.argv.slice(2);
const run = { wait, otp, ca, environment, report }[cmd];
if (!run) { console.error("usage: cluster.js wait | otp <port> | ca <url> <file> | environment <file> | report <junit> <exit>"); process.exit(2); }
Promise.resolve(run(...args)).catch((e) => { log(e.message); process.exit(1); });
