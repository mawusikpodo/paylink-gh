# The regression suite on the deployed cluster (#132)

A release is proven where it runs. After each deploy, the same journeys as `regression/run.sh`
(sign-up, KYC, transfers, partner access) run on the cluster, and the result lands on the deployed
commit in GitHub.

## Where it runs: inside the cluster

The suite needs more than the public URLs:

- account-service's internal API, to fund wallets;
- onboarding-service's log, for the one-time codes (console delivery, as on k3d);
- the cluster's ADMIN login.

A runner outside the cluster would need a way in: SSH open to GitHub's runners, or a self-hosted
runner on a public repository. Instead, the suite runs as a Kubernetes Job in `paylink`, and only
its result goes out.

## When: after Argo CD syncs

The new chart `deploy/helm/paylink-regression` gets an Argo CD Application of its own:

- A ConfigMap holds the deploy's `sourceCommit` and image tags, from the deploy branch's
  `images.yaml`. Each deploy changes it, so the Application syncs.
- The Job is a `PostSync` hook. Argo CD runs it after that sync, and deletes the previous run's Job
  first (`BeforeHookCreation`).
- Applications sync independently, so the Job first waits until every Deployment runs the expected
  tags, fully rolled out (20 minutes at most).

On demand, from a machine with kubectl: `deploy/scripts/regression-cluster.sh` starts the same Job
and waits for it. A GitHub workflow cannot start it, because nothing reaches into the cluster.

## The Job

One pod, with the newman image only:

| Container | Does |
| --- | --- |
| `wait` (init) | Waits for the rollout, through the Kubernetes API |
| `ca` (init, k3d only) | Fetches Pebble's root, so newman trusts the cluster's certificates |
| `otp` (sidecar) | Serves `GET /signups/<id>` on localhost from onboarding-service's log (Kubernetes API), like `otp-reader.py` |
| `suite` | newman with `regression/paylink.postman_collection.json`, then reports |

The helper is one Node.js file, `cluster.js`, run with the image's own Node.

- **Paths:** the gateway and the login through their public names and Traefik, as a customer
  reaches them. account-service's internal API is reached in the cluster.
- **Credentials:** the Secrets the apps already use (`paylink-auth-admin`, `paylink-auth-clients`),
  mounted as environment variables. Nothing new to manage.
- **Access:** the ServiceAccount `regression` may read Deployments and pods, and pods' logs, in
  `paylink`. Nothing else.
- **Network:** it may connect only to DNS, Traefik, account-service, the API server, Pebble (k3d)
  and GitHub (when reporting).

## The result in GitHub

The Job posts a commit status, `regression/<environment>`, on the deployed commit, with the
counts: success or failure. The token is a fine-grained one, for this repository only, with
"Commit statuses: write" and nothing else. It is kept in the Secret `paylink-regression-github`.
Without that Secret the Job still runs and logs its result; it just reports nowhere.

The workflow `regression-deployed.yml` follows each merge:

1. After main's CI has deployed, it waits for that commit's `regression/<environment>` status.
2. It passes or fails with the result, so a broken deploy shows in Actions and sends the usual
   e-mail.
3. On demand (`workflow_dispatch`), it shows the latest result for a commit.

It runs only when the repository variable `REGRESSION_ENVIRONMENT` is set (k3s once the node
exists, or k3d while the laptop's cluster stands in). Otherwise a sleeping laptop would fail every
merge.

## Test data

Every run makes its own customers: random phone numbers, new logins, its own idempotency keys. So
runs never collide, and repeated runs pass on a long-lived cluster (as they already did on k3d).
The data stays, like any customer's: it is how a ledger works, and the names ("Esi Regression",
"Yaw Limited") make it easy to recognise. Nothing deletes ledger entries.

## Against any deployed environment from a laptop

`STACK=env ENV_FILE=<file> regression/run.sh` (the retro action) starts nothing. It reads the URLs
and credentials from the file, so it runs wherever the internal API and the one-time codes are
reachable, for instance through `kubectl port-forward`.
