#!/usr/bin/env bash
# #130's cluster controls, shown working on a live cluster (docs/design/cluster-hardening.md,
# docs/security.md "Cluster"). One line per check; exits 1 if any fails. Changes nothing it does not
# remove again: short-lived probe pods, a ConfigMap, a support token.
#
#   deploy/scripts/hardening-check.sh               # KUBECONFIG, default ~/.kube/paylink-k3d
#
# The audit-log check reads the log in k3d's server container; on k3s it says where to look.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"
export KUBECONFIG=${KUBECONFIG:-$HOME/.kube/paylink-k3d}
NS=paylink
CLUSTER=${CLUSTER:-paylink}
passed=0 failed=0
ok() { printf '  ok    %s\n' "$*"; passed=$((passed + 1)); }
bad() { printf '  FAIL  %s\n' "$*"; failed=$((failed + 1)); }
expect() {  # expect <what> <wanted> <got>
  if [[ $3 == "$2" ]]; then ok "$1: $3"; else bad "$1: $3, wanted $2"; fi
}
image=$(kubectl -n $NS get sts postgres -o jsonpath='{.spec.template.spec.containers[0].image}')
probes=()
trap 'for p in "${probes[@]}"; do kubectl -n $NS delete pod "$p" --wait=false > /dev/null 2>&1 || true; done' EXIT

# A pod carrying an app's labels, so the app's NetworkPolicies select it. It never becomes Ready (its
# readiness check always fails), so the app's Service never sends it a request; its ReplicaSet does
# not adopt it (no pod-template-hash). Restricted, like the apps.
probe() {
  local name=$1 label=$2 labels='{}'
  [[ -n $label ]] && labels="{\"app.kubernetes.io/name\": \"$label\", \"app.kubernetes.io/part-of\": \"paylink\"}"
  kubectl -n $NS run "$name" --image="$image" --restart=Never --overrides="$(cat <<JSON
{"metadata": {"labels": $labels},
 "spec": {"automountServiceAccountToken": false, "enableServiceLinks": false,
  "securityContext": {"runAsNonRoot": true, "runAsUser": 70, "runAsGroup": 70, "seccompProfile": {"type": "RuntimeDefault"}},
  "containers": [{"name": "probe", "image": "$image", "command": ["sleep", "300"],
    "readinessProbe": {"exec": {"command": ["false"]}, "periodSeconds": 60},
    "resources": {"requests": {"cpu": "5m", "memory": "8Mi"}, "limits": {"memory": "32Mi"}},
    "securityContext": {"allowPrivilegeEscalation": false, "readOnlyRootFilesystem": true, "capabilities": {"drop": ["ALL"]}}}]}}
JSON
)" > /dev/null
  probes+=("$name")
}
reach() {  # reach <pod> <host> <port>: allowed or denied
  if kubectl -n $NS exec "$1" -- nc -z -w 3 "$2" "$3" < /dev/null > /dev/null 2>&1; then echo allowed; else echo denied; fi
}

echo "== Network: what a pod may reach, by the app it claims to be"
stamp=$(date +%s)
probe "probe-notification-$stamp" notification-service
probe "probe-gateway-$stamp" api-gateway
probe "probe-nobody-$stamp" ""
for p in "${probes[@]}"; do kubectl -n $NS wait --for=jsonpath='{.status.phase}'=Running "pod/$p" --timeout=2m > /dev/null; done
sleep 5   # the policy controller adds a new pod to its address sets
p=probe-notification-$stamp
echo " as notification-service:"
for t in postgres:5432:allowed kafka:9092:allowed auth-service:9000:allowed account-service:8081:allowed \
         redis:6379:denied transfer-service:8082:denied momo-simulator:8085:denied \
         kubernetes.default:443:denied 1.1.1.1:443:denied; do
  IFS=: read -r host port want <<< "$t"
  expect "$host:$port" "$want" "$(reach "$p" "$host" "$port")"
done
p=probe-gateway-$stamp
echo " as api-gateway:"
for t in redis:6379:allowed account-service:8081:allowed transfer-service:8082:allowed \
         postgres:5432:denied kafka:9092:denied momo-simulator:8085:denied 1.1.1.1:443:denied; do
  IFS=: read -r host port want <<< "$t"
  expect "$host:$port" "$want" "$(reach "$p" "$host" "$port")"
done
p=probe-nobody-$stamp
echo " as no app at all:"
expect "a name lookup (DNS)" resolved \
  "$(kubectl -n $NS exec "$p" -- nslookup -type=a postgres.$NS.svc.cluster.local > /dev/null 2>&1 && echo resolved || echo failed)"
for t in postgres:5432 auth-service:9000 api-gateway:8080; do
  IFS=: read -r host port <<< "$t"
  expect "$host:$port" denied "$(reach "$p" "$host" "$port")"
done

echo "== Databases: each service's login, its own database only"
roles=$(kubectl -n $NS get sts postgres -o jsonpath='{.spec.template.spec.containers[?(@.name=="roles")].env[?(@.name=="ROLES")].value}')
[[ -n $roles ]] || bad "no roles sidecar beside Postgres"
pairs=($roles)
# psql_as <role> <database> <sql>: the password from the Secret, over stdin, never on a command line.
# Over the network (the pod's own address trusts 127.0.0.1), as the apps connect.
psql_as() {
  kubectl -n $NS get secret paylink-db-users -o jsonpath="{.data.$1}" | base64 -d \
    | kubectl -n $NS exec -i postgres-0 -c postgres -- sh -c \
        'read -r p; PGPASSWORD=$p psql -X -At -h postgres -U "$1" -d "$2" -c "$3" 2>&1 | tail -1' _ "$1" "$2" "$3"
}
for i in "${!pairs[@]}"; do
  role=${pairs[$i]%%=*} db=${pairs[$i]#*=}
  other=${pairs[$(( (i + 1) % ${#pairs[@]} ))]#*=}
  expect "$role into $db" "1" "$(psql_as "$role" "$db" 'SELECT 1')"
  got=$(psql_as "$role" "$other" 'SELECT 1')
  expect "$role into $other" refused "$([[ $got == *"CONNECT privilege"* ]] && echo refused || echo "$got")"
done
for t in "account_service=account_db" "onboarding_service=onboarding_db"; do
  role=${t%%=*} db=${t#*=}
  got=$(psql_as "$role" "$db" "UPDATE audit_log SET actor = 'x' WHERE false")
  expect "$role: UPDATE audit_log" refused "$([[ $got == *"permission denied"* ]] && echo refused || echo "$got")"
  got=$(psql_as "$role" "$db" 'DROP TRIGGER audit_log_no_update_or_delete ON audit_log')
  expect "$role: DROP TRIGGER on audit_log" refused "$([[ $got == *"must be owner"* ]] && echo refused || echo "$got")"
  expect "$role: may read audit_log" yes "$(psql_as "$role" "$db" 'SELECT count(*) >= 0 FROM audit_log' | sed 's/^t$/yes/')"
done

echo "== Pod Security: every container in $NS"
for p in "${probes[@]}"; do kubectl -n $NS delete pod "$p" --wait=false > /dev/null; done; probes=()
kubectl -n $NS get pods -o json | jq -r '
  .items[] | .metadata.name as $pod | .spec.securityContext as $psc
  | (.spec.initContainers // []) + .spec.containers | .[]
  | [$pod + "/" + .name,
     (.securityContext.readOnlyRootFilesystem == true),
     ((.securityContext.runAsNonRoot // $psc.runAsNonRoot) == true),
     ((.securityContext.capabilities.drop // []) | index("ALL") != null)]
  | @tsv' | while IFS=$'\t' read -r c ro nonroot dropped; do
    [[ $c == probe-* ]] && continue
    if [[ $ro == true && $nonroot == true && $dropped == true ]]; then
      echo "ok|$c"
    else
      echo "bad|$c: read-only root $ro, non-root $nonroot, capabilities dropped $dropped"
    fi
  done > "${TMPDIR:-/tmp}/hardening-pods.$$"
n=$(grep -c '^ok|' "${TMPDIR:-/tmp}/hardening-pods.$$" || true)
ok "$n containers: read-only root, non-root, all capabilities dropped"
while IFS='|' read -r _ line; do bad "$line"; done < <(grep '^bad|' "${TMPDIR:-/tmp}/hardening-pods.$$" || true)
rm -f "${TMPDIR:-/tmp}/hardening-pods.$$"
got=$(kubectl -n $NS run privileged-check --image="$image" --privileged --restart=Never --dry-run=server 2>&1 || true)
expect "a privileged pod" refused "$([[ $got == *"violates PodSecurity"* ]] && echo refused || echo "$got")"
expect "the namespace's level" restricted "$(kubectl get ns $NS -o jsonpath='{.metadata.labels.pod-security\.kubernetes\.io/enforce}')"

echo "== Kubernetes audit log"
node=k3d-$CLUSTER-server-0
if docker inspect "$node" > /dev/null 2>&1; then
  name=audit-check-$stamp
  kubectl -n $NS create configmap "$name" > /dev/null
  kubectl -n $NS delete configmap "$name" > /dev/null
  sleep 2
  got=$(docker exec "$node" sh -c "grep -h '\"name\":\"$name\"' /var/lib/rancher/k3s/server/logs/audit*.log" \
        | jq -r 'select(.stage == "ResponseComplete" and (.verb == "create" or .verb == "delete"))
                 | .verb + " by " + .user.username' | sort -u | paste -sd, -)
  expect "a ConfigMap made and deleted, in the log" "create by system:admin,delete by system:admin" "$got"
  ok "retention: $(docker exec "$node" sh -c 'cat /etc/rancher/k3s/config.yaml.d/audit.yaml' | grep -oE 'max(age|backup|size)=[0-9]+' | paste -sd' ' -)"
else
  echo "  (not k3d: on the node, sudo tail /var/lib/rancher/k3s/server/logs/audit.log)"
fi

echo "== Support's read-only kubeconfig"
support=$(KUBECONFIG=$KUBECONFIG deploy/scripts/support-kubeconfig.sh 1 | sed -n 's/.*: //p')
sk() { KUBECONFIG=$support kubectl "$@" 2>&1; }
expect "list pods" allowed "$(sk -n $NS get pods -o name > /dev/null && echo allowed || echo refused)"
expect "read a pod's logs" allowed "$(sk -n $NS logs sts/postgres -c postgres --tail=1 > /dev/null && echo allowed || echo refused)"
for t in "get secrets:-n $NS get secrets" "delete a pod:-n $NS delete pod postgres-0 --dry-run=server" \
         "scale a deployment:-n $NS scale deploy/api-gateway --replicas=2 --dry-run=server" \
         "exec into a pod:-n $NS exec postgres-0 -c postgres -- true"; do
  what=${t%%:*}; args=${t#*:}
  # shellcheck disable=SC2086
  got=$(sk $args || true)
  expect "$what" refused "$([[ $got == *"forbidden"* || $got == *"Forbidden"* ]] && echo refused || echo "$got")"
done
rm -f "$support"

echo "== $passed passed, $failed failed"
(( failed == 0 ))
