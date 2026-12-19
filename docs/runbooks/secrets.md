# Runbook: the cluster's secrets

The k3s cluster's secrets live in Git, sealed (#128): `deploy/sealed/k3s/<secret>.yaml`. Each file is
encrypted with the cluster's public key (`cert.pem`, beside them), and only the Sealed Secrets
controller in that cluster holds the private key that opens them. The files can be read by anyone and
are useless outside the cluster. Every value was generated for the cluster by
`deploy/scripts/sealed-secrets.sh`, none copied from `deploy/.env`.

Setting it up on the node is `docs/deploy.md` section 4. This page is for afterwards.

## Rules

- **Change a secret only with `sealed-secrets.sh`, then commit the file at once.** The cluster and
  Git must hold the same values. Once Argo CD deploys from Git (#129), an uncommitted change is undone
  at the next sync.
- **Never `kubectl edit` a Secret listed below.** The controller puts the sealed value back.
- **Never `kubectl delete sealedsecret`.** It deletes the Secret too; the apps fail at their next
  restart.
- **The controller's private key is kept outside the cluster** (see "The controller's key"). Without
  it, every file in `deploy/sealed/k3s/` is unreadable, and every secret must be made again.

## What is sealed

| Secret | Keys | Used by | Rotate |
| --- | --- | --- | --- |
| `paylink-db` | username, password | Postgres's superuser: the backups, a restore, an operator's psql, the roles sidecar. Not the apps since #130 | `rotate`; also changes the password in Postgres |
| `paylink-db-users` | one per service role: auth_service, account_service, transfer_service, onboarding_service, notification_service, momo_simulator, ghipss_simulator | each app with a database (its own key), and Postgres's roles sidecar (#130) | `rotate`. The sidecar sets the new passwords within about a minute; `rotate` waits for it, then restarts the seven apps |
| `paylink-auth-clients` | transfer-service, onboarding-service, notification-service, demo-partner | auth-service and those clients | `rotate` |
| `paylink-auth-signing-key` | auth-signing-key.pem | auth-service | `rotate`. Logs everyone out (below) |
| `paylink-momo-webhook` | secret | transfer-service, momo-simulator | `rotate` |
| `paylink-onboarding-otp` | key | onboarding-service | `rotate`. Codes already sent stop working |
| `paylink-redis` | gateway, auth-service, users.acl | Redis (loads `users.acl`: the users' rules and password hashes), api-gateway, auth-service (#147) | `rotate`. Redis restarts first, then the two apps |
| `paylink-auth-admin` | username, password | auth-service (creates the first ADMIN) | Not by `rotate`: a new ADMIN, below |
| `paylink-backup-crypt` | passphrase, salt | the backup CronJob | Not by `rotate`: below |
| `paylink-backup-store` | endpoint, region, bucket, access-key-id, secret-access-key | the backup CronJob | A new key from Oracle, then `import` |
| `paylink-regression-github` | token | the regression Job (#132): a fine-grained GitHub token, this repository, "Commit statuses" only | A new token on GitHub, then `import` |

## Rotate one secret

When a value may have leaked, or on a schedule. With `KUBECONFIG=~/.kube/paylink-k3s` and the tunnel
open (`docs/deploy.md` 1.4):

```bash
deploy/scripts/sealed-secrets.sh rotate k3s <secret>
git add deploy/sealed/k3s/<secret>.yaml && git commit -m "Rotate <secret>"   # now, then push
```

The script checks the cluster is the one the files were sealed for, and makes new values. Then it
seals and applies them, and waits until the controller has opened the new file. It restarts what
uses the secret, all together.

| Secret | Time on k3d | What people notice |
| --- | --- | --- |
| `paylink-db` | 75 s, restarting one at a time (#128). Since #149 they restart together; all eight restarting at once took 41 s | Nothing. Postgres gets the new password first (open connections carry on). Since #130 no app uses it, so none restarts |
| `paylink-db-users` | not timed yet (#130 was tested on k3d's unsealed secrets) | Nothing expected: open connections carry on; between the sidecar's change and an app's restart, a new connection from that app is refused, and Hikari retries |
| `paylink-auth-clients` | 42 s | Service-to-service calls needing a new token fail for a few seconds, between auth-service's restart and the client's |
| `paylink-auth-signing-key` | 11 s | Tokens signed with the old key are refused: everyone logs in again, and a partner's token is refused until it asks for a new one |
| `paylink-momo-webhook` | 21 s | A MoMo callback in flight may fail its signature check; the simulator retries it with backoff |
| `paylink-onboarding-otp` | 11 s | A customer part-way through signing up needs a new code |
| `paylink-redis` | not timed yet (#147 was tested on k3d's unsealed secrets) | Until the gateway and auth-service restart: the gateway's rate limits are off (it fails open), and a login gets 503 "try again in a minute". Logins in progress survive: sessions are in Redis's data, not its users |

During a rollout each old pod keeps its connection pool while the new one opens its own. Before #149
that took all seven past Postgres's limit ("too many clients"), so #128 restarted them one at a time.
The pools are now sized so every app can restart at once (`helm-check.sh` checks it).

## Replace the ADMIN

`paylink-auth-admin` only creates the ADMIN if its username doesn't exist yet, so a new password for
the same username would change nothing. To replace it (a leak, or a person leaving):

```bash
git rm deploy/sealed/k3s/paylink-auth-admin.yaml
ADMIN_USERNAME=<new e-mail> deploy/scripts/sealed-secrets.sh generate k3s   # shows the new password once
deploy/scripts/sealed-secrets.sh apply k3s
kubectl -n paylink rollout restart deploy/auth-service
API=https://api.<domain> deploy/scripts/login-check.sh https://login.<domain> <new e-mail>   # LOGIN OK
# Then turn the old one off:
kubectl -n paylink exec -i postgres-0 -- psql -U paylink -d auth_db \
  -c "UPDATE users SET enabled = false WHERE username = '<old e-mail>'"
git add deploy/sealed/k3s && git commit -m "Replace the ADMIN"
```

Tested on k3d: the new ADMIN logs in and the gateway accepts its token; the old one is refused.

## The backups' keys

`paylink-backup-crypt` encrypts every backup. A new passphrase would make every existing backup
unreadable to the restore, so the script refuses to rotate it. If it leaked:

1. Keep the old values (your password manager) until the last backup made with them has been
   deleted: 14 days.
2. `git rm deploy/sealed/k3s/paylink-backup-crypt.yaml`, then `sealed-secrets.sh generate k3s` (new
   values, shown once: store them), `apply k3s`, and commit.
3. Run a backup now: `kubectl -n paylink create job backup-now --from=cronjob/postgres-backup`.
4. Until day 14, restore older backups with the old values (`docs/runbooks/restore.md`).

`paylink-backup-store` is the bucket's key from Oracle. Make a new Customer secret key in the
console (`docs/deploy.md` 2.1), put the values in a file as in 2.2, then
`sealed-secrets.sh import k3s paylink-backup-store <file>`, `apply k3s`, delete the file and the old
key in the console, and commit.

## The controller's key

The controller made its key pair when it was installed. Automatic renewal is off, so there is one key
and one backup:

```bash
deploy/scripts/sealed-secrets.sh backup-key ~/sealing-key.yaml
# Into your password manager (as a file), then:
shred -u ~/sealing-key.yaml
```

Do this right after installing, and again only if the controller is ever installed without a
restored key.

**Restore it** on a rebuilt node, or on a new one, *before* installing the controller:

```bash
kubectl apply -f sealing-key.yaml                 # from the password manager
deploy/scripts/sealed-secrets.sh install          # finds the key, makes none
deploy/scripts/sealed-secrets.sh apply k3s        # every file opens
```

Tested on k3d. With the key lost and the controller reinstalled, `apply` refused: the cluster's
certificate no longer matched `cert.pem`. With the key restored first, all eight files opened in
4 s.

**If the key is lost for good:** the files in Git are useless. Move `deploy/sealed/k3s` aside, then
run `cert k3s` and `generate k3s` (all new values, the two shown-once values with them), import the
bucket key again, `apply k3s`, and commit. Postgres keeps its old password in its data, so set the
new one as `rotate` does:

```bash
kubectl -n paylink get secret paylink-db -o jsonpath='{.data.password}' | base64 -d \
  | kubectl -n paylink exec -i postgres-0 -- sh -c \
      'read -r p; printf "ALTER USER \"%s\" PASSWORD '"'"'%s'"'"';\n" "$POSTGRES_USER" "$p" | psql -q -U "$POSTGRES_USER" -d postgres'
```

Then restart every app. Backups made before need the old backup keys from the password manager.

## Locally

The k3d cluster uses `deploy/.env` by default. `SECRETS=sealed deploy/scripts/k3d-up.sh` sets a
cluster up the k3s way instead: controller, generated values, sealed files in `deploy/sealed/k3d-<cluster>/`
(not committed: a new cluster has a new key). On a fresh cluster only, because Postgres takes its
password when its volume is created. See `docs/runbooks/local-cluster.md`.
