#!/usr/bin/env bash
# Restores PayLink's databases from an encrypted backup (#126). docs/runbooks/restore.md.
#
#   deploy/scripts/restore.sh latest all                   # drill: every database into <db>_restore,
#                                                          # checked, then dropped. Live data untouched
#   deploy/scripts/restore.sh 20261216T013000Z account_db  # drill, one backup, one database
#   deploy/scripts/restore.sh --replace latest account_db  # the real thing: replaces the live
#                                                          # database; its app must be scaled to 0
#   KEEP=true deploy/scripts/restore.sh latest account_db  # drill, keep account_db_restore to inspect
#
# Each database is checked three ways: the dump's sha256 against the backup's MANIFEST; the
# restored data's fingerprint (rows per table, every balance) against the one taken in pg_dump's
# own snapshot; and, for account_db, the ledger checks (each balance is its credits minus debits,
# matches its last entry, and all balances sum to zero).
#
# Runs in the cluster as a pod (the backup's scripts, keys and network access). KUBECONFIG picks
# the cluster; the default is the local k3d one.
set -euo pipefail
cd "$(dirname "$0")/../.."
eval "$(deploy/scripts/k8s-tools.sh env)"
export KUBECONFIG=${KUBECONFIG:-$HOME/.kube/paylink-k3d}

mode=drill
if [[ ${1:-} == --replace ]]; then mode=replace; shift; fi
stamp=${1:-}; dbs=${2:-}
[[ -n $stamp && -n $dbs ]] || { sed -n '2,12p' "$0" >&2; exit 2; }
[[ $stamp == latest || $stamp =~ ^[0-9]{8}T[0-9]{6}Z$ ]] || { echo "Backup: latest or a stamp like 20261216T013000Z" >&2; exit 2; }
names='^[a-z_ ]+$'
[[ $dbs =~ $names ]] || { echo "Databases: all, or names like account_db" >&2; exit 2; }

if [[ $mode == replace ]]; then
  [[ $dbs != all ]] || { echo "--replace takes named databases, one app at a time" >&2; exit 2; }
  for db in $dbs; do
    case $db in
      account_db) app=account-service ;; transfer_db) app=transfer-service ;; auth_db) app=auth-service ;;
      onboarding_db) app=onboarding-service ;; notification_db) app=notification-service ;;
      momo_db) app=momo-simulator ;; ghipss_db) app=ghipss-simulator ;; *) echo "Unknown database $db" >&2; exit 2 ;;
    esac
    replicas=$(kubectl -n paylink get deploy "$app" -o jsonpath='{.status.replicas}')
    [[ ${replicas:-0} == 0 ]] || { echo "$app still runs ($replicas pods): kubectl -n paylink scale deploy/$app --replicas=0 first (and pause Argo CD's sync, #129)" >&2; exit 2; }
  done
  read -r -p "Replace the LIVE $dbs from backup $stamp? Type the database name(s) to confirm: " answer
  [[ $answer == "$dbs" ]] || { echo "Not confirmed; nothing done." >&2; exit 1; }
fi

job=restore-$(date -u +%m%d%H%M%S)
start=$(date +%s)
kubectl -n paylink apply -f - > /dev/null <<EOF
apiVersion: batch/v1
kind: Job
metadata:
  name: $job
  labels: {app.kubernetes.io/name: postgres-backup, app.kubernetes.io/part-of: paylink, app.kubernetes.io/component: restore}
spec:
  backoffLimit: 0
  activeDeadlineSeconds: 3600
  ttlSecondsAfterFinished: 86400
  template:
    metadata:
      # The backup's label: the NetworkPolicies let it reach Postgres and the backup store.
      labels: {app.kubernetes.io/name: postgres-backup, app.kubernetes.io/part-of: paylink, app.kubernetes.io/component: restore}
    spec:
      restartPolicy: Never
      automountServiceAccountToken: false
      enableServiceLinks: false
      securityContext:
        runAsNonRoot: true
        runAsUser: 70
        runAsGroup: 70
        fsGroup: 70
        seccompProfile: {type: RuntimeDefault}
      initContainers:
        - name: fetch
          image: $(kubectl -n paylink get cronjob postgres-backup -o jsonpath='{.spec.jobTemplate.spec.template.spec.containers[0].image}')
          command: [sh, /scripts/fetch.sh]
          env:
            - {name: BACKUP_STAMP, value: "$stamp"}
$(kubectl -n paylink get cronjob postgres-backup -o json | jq -r '.spec.jobTemplate.spec.template.spec.containers[0].env' \
    | python3 -c 'import json,sys; [print("            - " + json.dumps(e)) for e in json.load(sys.stdin)]')
          securityContext: {allowPrivilegeEscalation: false, readOnlyRootFilesystem: true, capabilities: {drop: [ALL]}}
          volumeMounts:
            - {name: scripts, mountPath: /scripts, readOnly: true}
            - {name: restore, mountPath: /restore}
            - {name: tmp, mountPath: /tmp}
      containers:
        - name: restore
          image: $(kubectl -n paylink get sts postgres -o jsonpath='{.spec.template.spec.containers[0].image}')
          command: [sh, /scripts/restore.sh]
          env:
            - {name: RESTORE_DBS, value: "$dbs"}
            - {name: RESTORE_MODE, value: "$mode"}
            - {name: RESTORE_KEEP, value: "${KEEP:-false}"}
            - {name: PGHOST, value: postgres}
            - {name: PGUSER, valueFrom: {secretKeyRef: {name: paylink-db, key: username}}}
            - {name: PGPASSWORD, valueFrom: {secretKeyRef: {name: paylink-db, key: password}}}
          resources:
            requests: {cpu: 100m, memory: 128Mi}
            limits: {memory: 512Mi}
          securityContext: {allowPrivilegeEscalation: false, readOnlyRootFilesystem: true, capabilities: {drop: [ALL]}}
          volumeMounts:
            - {name: scripts, mountPath: /scripts, readOnly: true}
            - {name: restore, mountPath: /restore, readOnly: true}
            - {name: tmp, mountPath: /tmp}
      volumes:
        - {name: scripts, configMap: {name: postgres-backup-scripts}}
        - {name: restore, emptyDir: {sizeLimit: 4Gi}}
        - {name: tmp, emptyDir: {}}
EOF
echo "Job $job: $mode of $dbs from backup $stamp"
for _ in $(seq 1 720); do
  state=$(kubectl -n paylink get job "$job" -o jsonpath='{.status.succeeded}/{.status.failed}')
  [[ $state == 1/ || $state == /1 ]] && break
  sleep 5
done
pod=$(kubectl -n paylink get pods -l "job-name=$job" -o name | head -1)
kubectl -n paylink logs "$pod" -c fetch | grep -v NOTICE || true
kubectl -n paylink logs "$pod" -c restore 2> /dev/null \
  || echo "The restore did not run: fetching or decrypting the backup failed (above). Nothing was changed."
echo "Wall clock, pod start to finish: $(( $(date +%s) - start ))s"
[[ $state == 1/ ]]
