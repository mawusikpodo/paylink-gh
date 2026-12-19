# Local cluster: PayLink on k3d

All of PayLink on your laptop, from the same Helm charts as the k3s node: k3s running inside Docker
(k3d). Use it to try a chart change before a PR, or to run the regression suite and the rollout
test against Kubernetes. Background: ADR 006 and `docs/design/phase5-delivery.md` (#125).

## Before you start

- Docker, and about 5 GB of free memory. Stop the compose stack and anything running the jars:
  memory, and the cluster also uses 8081.
- Free ports on 127.0.0.1: 443 (HTTPS, Traefik), 8000 (plain HTTP, Traefik) and 8081.
- Internet access for DNS: the public names are `*.127.0.0.1.sslip.io`, which sslip.io's DNS answers
  with 127.0.0.1.
- `deploy/scripts/dev-secrets.sh` run once (the cluster's secrets come from `deploy/.env`).
- The images: `./mvnw install -DskipTests && deploy/scripts/build-images.sh`.

k3d, helm, kubectl and kubeconform are fetched by `deploy/scripts/k8s-tools.sh` into
`~/.cache/paylink-tools`, pinned and checksummed. Nothing is installed system-wide. To use them in
your shell:

```bash
eval "$(deploy/scripts/k8s-tools.sh env)"
export KUBECONFIG=~/.kube/paylink-k3d     # the cluster's own file; ~/.kube/config is not touched
```

A `kubectl` that links to minikube ignores `KUBECONFIG`; the line above puts the real one first.

## Up, change, down

| What | Command | Time |
| --- | --- | --- |
| Cluster, edge, secrets, data stores, eight apps | `deploy/scripts/k3d-up.sh` | about 5 min the first time |
| After `k3d cluster start paylink`, or a change to the edge | `deploy/scripts/k3d-up.sh edge` | about 1 min |
| After rebuilding images, or changing a chart or values | `deploy/scripts/k3d-up.sh apps` | about 1 min; only changed apps roll |
| Regression suite against the cluster | `STACK=k3d regression/run.sh` | under a minute |
| Requests dropped during a deploy | `load/rollout.sh` | 5 min |
| Check the charts as CI does | `deploy/scripts/helm-check.sh` | seconds |
| After a change to #130's cluster controls (namespace, audit policy, support access, the services' database logins) | `deploy/scripts/k3d-up.sh hardening` | seconds; a minute and every pod restarted if the audit policy changed |
| Show every #130 control working: network, databases, Pod Security, audit log, support access | `deploy/scripts/hardening-check.sh` | about 1 min |
| A read-only kubeconfig for support, valid 8 hours | `deploy/scripts/support-kubeconfig.sh` | seconds |
| A second cluster with secrets sealed as on k3s (#128): stop `paylink` first, same ports | `k3d cluster stop paylink; CLUSTER=sealtest SECRETS=sealed deploy/scripts/k3d-up.sh` | about 4 min |
| The suite against it | `KUBECONFIG_K3D=~/.kube/sealtest-k3d LOCAL_CA=~/.kube/sealtest-k3d-ca.pem STACK=k3d regression/run.sh` | under a minute |
| Everything gone, volumes included | `k3d cluster delete paylink` | seconds |

From the laptop, as on the node (#127), over HTTPS through Traefik:

| What | Address |
| --- | --- |
| The gateway, the public API | https://api.127.0.0.1.sslip.io |
| The login: the form, tokens, keys, OpenID metadata | https://login.127.0.0.1.sslip.io |
| account-service's internal API, for the regression suite's setup only | http://localhost:8081 |

Plain HTTP (http://api.127.0.0.1.sslip.io:8000/...) answers 301 to HTTPS. On the login name only
the endpoints a client needs have a route: `/internal`, `/actuator` and `/v3/api-docs` answer 404.
Nothing else is reachable from outside the cluster.

The certificates come from Pebble, Let's Encrypt's test CA, running in the cluster: cert-manager
gets them through the same HTTP-01 challenge as on the node. They last 15 minutes, so renewal runs
all the time. Clients trust them through Pebble's root, which `k3d-up.sh` writes to
`~/.kube/paylink-k3d-ca.pem`:

```bash
curl --cacert ~/.kube/paylink-k3d-ca.pem https://login.127.0.0.1.sslip.io/.well-known/openid-configuration
```

For a browser or Postman, import that file as a CA. It is a test CA that exists only in this
cluster; Pebble makes a new one each time it starts.

## Argo CD (rehearsal of #129)

To rehearse delivery, Argo CD can run the cluster from Git. It uses k3d's values with the tags k3s
runs (`deploy/k3s`), pulled from GHCR rather than built here (`deploy/argocd/k3d-rehearsal.yaml`):

```bash
ROOT_VALUES=deploy/argocd/k3d-rehearsal.yaml deploy/scripts/argocd.sh install k3d
deploy/scripts/argocd.sh status          # about 10 minutes the first time: eight images to pull
STACK=k3d regression/run.sh
```

To try chart changes from a branch before they reach `main`: make a branch from `deploy/k3s`, merge
yours into it, push it, and install with `DEPLOY_BRANCH=<that branch>`. Delete it afterwards.
`allowCidrs` in the rehearsal file holds k3d's Docker network (`172.24.0.0/16` here); check yours
with `docker network inspect k3d-paylink`.

While Argo CD runs, `k3d-up.sh apps` and `kubectl edit` are undone within seconds (self-heal). To go
back to local images: `deploy/scripts/argocd.sh uninstall` (the apps keep running), then
`k3d-up.sh apps`.

## Looking inside

```bash
kubectl -n paylink get pods
kubectl -n paylink logs deploy/transfer-service -f
kubectl -n paylink top pods                 # memory against the limits
kubectl -n paylink describe pod <pod>       # why a pod is not ready: probes, OOMKilled, image
```

## When something is wrong

| Symptom | Cause | Fix |
| --- | --- | --- |
| `ErrImageNeverPull` | The image isn't in the cluster | `deploy/scripts/build-images.sh`, then `k3d-up.sh apps` |
| A pod `OOMKilled` | The local limit (448 Mi) is too small for what you are doing | Raise it in `environments/k3d/common.yaml` for a session; don't measure performance locally |
| localhost:8081 times out | A NetworkPolicy refused the load balancer: the cluster was recreated by hand | `k3d-up.sh apps` |
| `port is already allocated` when creating | Something holds 443, 8000 or 8081 | Stop it, then `k3d cluster delete paylink && deploy/scripts/k3d-up.sh` |
| curl: `SSL certificate problem`, after a `k3d cluster start` | Pebble restarted with a new root, and forgot cert-manager's account | `k3d-up.sh edge`: a new account, new certificates, the new root in `~/.kube/paylink-k3d-ca.pem` |
| A Certificate stays `READY False` | See its challenge: `kubectl -n paylink get challenges -o wide` | "connection refused" from cert-manager's self-check: the in-cluster DNS rewrite is missing, `k3d-up.sh edge` |
| `could not resolve host` for `*.sslip.io` | No internet, or a DNS resolver that blocks answers with 127.0.0.1 | Add `127.0.0.1 api.127.0.0.1.sslip.io login.127.0.0.1.sslip.io` to `/etc/hosts` |

## Cluster hardening on an existing cluster (#130)

A cluster from before #130 needs four steps, in this order.

1. `deploy/scripts/k3d-up.sh hardening`. This:
   - makes `paylink-db-users`;
   - turns on the audit log (the server container restarts once, and every pod with it);
   - adds the support role.

   It does not deny egress yet: the apps have no egress rules of their own.
2. Deploy the charts: merge, and Argo CD syncs them; or `k3d-up.sh data` and `k3d-up.sh apps`.
   - Postgres restarts, now with its roles sidecar, and the apps roll onto their own logins.
   - Kafka's StatefulSet may need `kubectl -n paylink delete pod kafka-0`. A StatefulSet won't
     replace a pod that never became ready, and the first revision of #130's Kafka didn't.
3. `deploy/scripts/k3d-up.sh hardening` again: every app has egress rules now, so the namespace
   denies the rest.
4. The restart in step 1 also restarted Pebble, which forgets its certificates:
   `deploy/scripts/k3d-up.sh edge`. Then `deploy/scripts/hardening-check.sh` and
   `STACK=k3d regression/run.sh`.

The audit log is in the server container:
`docker exec k3d-paylink-server-0 tail /var/lib/rancher/k3s/server/logs/audit.log | jq .`

