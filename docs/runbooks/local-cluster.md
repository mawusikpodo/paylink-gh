# Local cluster: PayLink on k3d

All of PayLink on your laptop, from the same Helm charts as the k3s node: k3s running inside Docker
(k3d). Use it to try a chart change before a PR, or to run the regression suite and the rollout
test against Kubernetes. Background: ADR 006 and `docs/design/phase5-delivery.md` (#125).

## Before you start

- Docker, and about 5 GB of free memory. Stop the compose stack and anything running the jars: the
  cluster uses the same ports (8080, 9000, 8081).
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
| Cluster, secrets, data stores, eight apps | `deploy/scripts/k3d-up.sh` | about 4 min the first time |
| After rebuilding images, or changing a chart or values | `deploy/scripts/k3d-up.sh apps` | about 1 min; only changed apps roll |
| Regression suite against the cluster | `STACK=k3d regression/run.sh` | under a minute |
| Requests dropped during a deploy | `load/rollout.sh` | 5 min |
| Check the charts as CI does | `deploy/scripts/helm-check.sh` | seconds |
| Everything gone, volumes included | `k3d cluster delete paylink` | seconds |

From the laptop: the gateway is on http://localhost:8080, auth-service (logins, tokens) on
http://localhost:9000 and account-service on http://localhost:8081. That's the same as with the
jars, so Postman, the web portal and the regression suite work unchanged. Nothing else is
reachable from outside the cluster.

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
| localhost:8080 times out | A NetworkPolicy refused the load balancer: the app has no `nodePort` in `environments/k3d/<app>.yaml`, or the cluster was recreated by hand | `k3d-up.sh apps` |
| `port is already allocated` when creating | The jars or compose hold 8080, 9000 or 8081 | Stop them, then `k3d cluster delete paylink && deploy/scripts/k3d-up.sh` |
