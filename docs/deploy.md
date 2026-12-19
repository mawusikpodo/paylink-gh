# Deploying PayLink

How PayLink's cluster is built, from nothing, so it can be rebuilt the same way. The decisions behind
it are in [ADR 006](adr/006-containers-and-delivery.md) and the
[Phase 5 design note](design/phase5-delivery.md). Each story in Phase 5 adds its section here.

Nothing here is secret, and nothing secret is committed: no cloud credentials, no admin IP address,
no kubeconfig. Those stay in Oracle's console, in your shell and in `~/.kube`.

## 1. The node (#124)

One Oracle Cloud Always Free Arm VM (Ampere A1: 2 OCPU, 12 GB, Ubuntu 24.04 LTS) running
single-node k3s. The whole Always Free Arm allowance goes to this one VM.

### 1.1 Oracle account and network (console)

1. **Sign up** at oracle.com/cloud/free. The home region cannot be changed later, and A1 capacity
   differs by region: pick one near Ghana with A1 shapes (e.g. UK South, London, or Germany Central,
   Frankfurt). Signup needs a card for verification. Always Free resources are not charged.
   - "Out of host capacity" when creating the VM is common on free accounts. Retry at another
     time, or in another availability domain. Upgrading the account to Pay As You Go gives
     Always Free shapes priority and still charges nothing for them. If you do, first set a budget
     with an alert at 1 USD (Billing, Budgets).
   - If signup or capacity fails for good, ADR 006's fallback is an x86 VPS with at least 16 GB.
     Record the reason in `docs/progress.md`.
2. **Network:** Networking, Virtual cloud networks, Start VPC Wizard, "Create VCN with Internet
   Connectivity". Name it `paylink`; keep the defaults.
3. **Security list** of the public subnet (Default Security List for paylink), ingress rules:

   | Source | Protocol and port | For |
   | --- | --- | --- |
   | your IP, as `a.b.c.d/32` | TCP 22 | SSH, you only |
   | `0.0.0.0/0` | TCP 80 | HTTP (redirects to HTTPS, #127) |
   | `0.0.0.0/0` | TCP 443 | HTTPS |

   Delete the wizard's default rule allowing 22 from `0.0.0.0/0`. Keep its ICMP rules: path-MTU
   discovery needs them. Port 6443, the Kubernetes API, is never opened (1.4).

   Your IP: `curl -s https://checkip.amazonaws.com`. If your ISP changes it, see 1.6.

### 1.2 The VM (console)

Compute, Instances, Create instance:

- **Name** `paylink-k3s`. **Image** Canonical Ubuntu 24.04 (the full image, not Minimal).
- **Shape** Ampere, `VM.Standard.A1.Flex`, **2 OCPUs, 12 GB**.
- **Networking** the `paylink` VCN's public subnet, with a public IPv4 address.
- **SSH key** upload your public key. Make one just for this VM:
  `ssh-keygen -t ed25519 -f ~/.ssh/paylink-oracle`.
- **Boot volume** 100 GB (the free allowance is 200 GB in all; the rest stays for backups, #126).

When it is Running, note its public IP; below it is `$NODE`. Check you can log in:
`ssh -i ~/.ssh/paylink-oracle ubuntu@$NODE`.

### 1.3 Harden the host and install k3s

From the repo, on your laptop:

```bash
NODE=<public IP>
scp -i ~/.ssh/paylink-oracle -r deploy/cluster ubuntu@$NODE:
ssh -i ~/.ssh/paylink-oracle ubuntu@$NODE
# on the node:
sudo passwd ubuntu     # a console-only password for 1.6's recovery; SSH never accepts it
sudo ADMIN_CIDR=<your IP>/32 ~/cluster/bootstrap-node.sh
```

[`deploy/cluster/bootstrap-node.sh`](../deploy/cluster/bootstrap-node.sh) is safe to run again.
It does the following:

| Step | What it does |
| --- | --- |
| Lock-out guard | Refuses to run unless the SSH connection it runs over comes from inside `ADMIN_CIDR` |
| Updates | Applies Ubuntu's updates and turns on unattended security upgrades, with a reboot at 03:30 when a kernel or glibc fix needs one |
| SSH | Keys only, no root login, no password or keyboard-interactive, 3 tries; only local port forwarding (for kubectl) |
| Firewall | Replaces the image's iptables rules with `ufw`: 22 from `ADMIN_CIDR`, 80 and 443 from anywhere, k3s's pod and service ranges; pods cannot reach the instance metadata service |
| Kernel | The settings the kubelet requires with `protect-kernel-defaults` |
| k3s | Pinned version (`K3S_VERSION`) with [`k3s-config.yaml`](../deploy/cluster/k3s-config.yaml): secrets encrypted at rest, memory reserved for the OS and k3s, root-only kubeconfig, and the API server's audit log ([`audit-policy.yaml`](../deploy/cluster/audit-policy.yaml), 30 days, 1 GB at most, #130). Waits for the node, CoreDNS, metrics-server and Traefik |

### 1.4 kubectl from the laptop

The API server listens on the node's port 6443, which neither firewall opens. kubectl reaches it
through an SSH tunnel instead. So a stolen kubeconfig is useless without an SSH key, and the API
server is not exposed to the internet's scanners.

```bash
export SSH_OPTS="-i ~/.ssh/paylink-oracle"
deploy/scripts/k3s-kubeconfig.sh fetch ubuntu@$NODE    # once: writes ~/.kube/paylink-k3s (mode 600)
deploy/scripts/k3s-kubeconfig.sh tunnel ubuntu@$NODE   # leave it running in a terminal
export KUBECONFIG=~/.kube/paylink-k3s
kubectl get nodes          # paylink-k3s   Ready
kubectl top node           # memory against ADR 006's 12 GB budget
```

If `kubectl` is minikube's (`ls -l $(command -v kubectl)` points at `minikube`), it ignores
`KUBECONFIG` and talks to minikube. Use the official kubectl from dl.k8s.io for this cluster.

### 1.5 Checks

The checks to run once the node is built:

```bash
# from the laptop
nc -zv -w5 $NODE 6443                          # must fail: the API server is not public
ssh -o PubkeyAuthentication=no ubuntu@$NODE    # must fail: "Permission denied (publickey)"
curl -sI http://$NODE | head -1                # Traefik answers: 404 until #127 adds routes
# on the node
sudo ufw status verbose
sudo k3s secrets-encrypt status
systemctl status unattended-upgrades --no-pager
```

### 1.6 Tested before the real thing

`bootstrap-node.sh` was run on a local KVM VM built from Ubuntu's 24.04 cloud image (amd64, 2 CPU,
4 GB) before running it on Oracle. On that VM:

| Check | Result |
| --- | --- |
| Guard: `ADMIN_CIDR` excluding the SSH client | refused, exit 2, nothing changed |
| First run | 110 s to a Ready node with CoreDNS, metrics-server and Traefik |
| Second run | 39 s, exit 0, nothing to change |
| `kubectl get nodes` and `kubectl top node` from the laptop, through the tunnel | Ready; 813 Mi in use with nothing deployed |
| API port 6443 from outside | not reachable |
| SSH with a password | `Permission denied (publickey)` |
| Port 80 | Traefik's 404 |
| A pod: cluster DNS, then the internet | both work through `ufw` |
| A Secret in k3s's datastore | no plaintext, stored as `k8s:enc:aescbc` |
| Reboot | ufw, kernel settings, k3s and unattended upgrades back; Traefik answering 20 s after boot |

Two things this caught:
- On Ubuntu 24.04 `who` no longer lists SSH logins, so the guard finds the SSH client through the
  process tree instead.
- Traefik's Deployment appears only after k3s's Helm job runs, so the script waits for it to exist.

### 1.7 Recovery

- **Your IP changed and SSH times out.** Edit the security list's port-22 rule in the console.
  Then open the instance's Console connection (Instance, Resources, Console connection, Launch
  Cloud Shell connection) and log in as `ubuntu` with the password from 1.3. Run
  `sudo ufw allow from <new IP>/32 to any port 22 proto tcp`, then delete the old rule
  (`sudo ufw status numbered`, `sudo ufw delete <n>`).
- **Rebuild from nothing.** Terminate the instance, including its boot volume, then repeat 1.2 to
  1.4. Data on the node is lost; restoring it is #126's runbook.

## 2. Backups (#126)

Every night the `postgres-backup` CronJob dumps every database, encrypts the dumps, uploads them to
an Oracle Object Storage bucket and deletes those older than 14 days. Restoring, and checking a
backup restores, is [`docs/runbooks/restore.md`](runbooks/restore.md). The free allowance is 20 GB;
a night's backup is a few MB now.

### 2.1 Bucket and keys (console)

Give the backup a user of its own that can write objects in one bucket and do nothing else. A key
leaked from the cluster then reaches only ciphertext in that bucket.

1. **Bucket:** Storage, Buckets, Create bucket. Name `paylink-backups`, Standard tier, private
   (the default). Note the **namespace** on the bucket's page.
2. **Group and policy:** Identity, Domains, Default domain, Groups, Create group `paylink-backup`.
   Then Identity, Policies, Create policy in the root compartment (or the bucket's):
   ```text
   Allow group paylink-backup to read buckets in tenancy
   Allow group paylink-backup to manage objects in tenancy where target.bucket.name = 'paylink-backups'
   ```
3. **User:** create `paylink-backup` with no console password, and add it to the group. On its
   page, Customer secret keys, Generate secret key. Copy the secret now: it is shown once. The
   access key is listed beside it.
4. **Endpoint** (S3-compatible): `https://<namespace>.compat.objectstorage.<region>.oraclecloud.com`,
   with the region's identifier (e.g. `uk-london-1`).

### 2.2 The bucket's key, sealed

The backups' encryption keys (`paylink-backup-crypt`) are generated with the cluster's other secrets
in section 4. The bucket's key comes from Oracle, so it is sealed from a file, which keeps it out of
your shell history and the process list. Do this after section 4.2:

```bash
umask 077; f=$(mktemp)
cat > "$f" <<'VALUES'
endpoint=https://<namespace>.compat.objectstorage.<region>.oraclecloud.com
region=<region>
bucket=paylink-backups
access-key-id=<access key>
secret-access-key=<secret key>
VALUES
deploy/scripts/sealed-secrets.sh import k3s paylink-backup-store "$f"
shred -u "$f"
deploy/scripts/sealed-secrets.sh apply k3s
git add deploy/sealed/k3s/paylink-backup-store.yaml && git commit -m "Seal the backup bucket's key"
```

### 2.3 Checks

```bash
kubectl -n paylink create job backup-now --from=cronjob/postgres-backup
kubectl -n paylink logs job/backup-now -c upload     # "Uploaded ... (encrypted)", then what is kept
deploy/scripts/restore.sh latest all                 # the drill: ends with RESTORE OK
```

In the console the bucket shows `paylink/<stamp>/<db>.dump.bin` files. They are ciphertext; only
the names are readable.

## 3. Public HTTPS (#127)

Two names reach the cluster: `api.<domain>` is the gateway, `login.<domain>` the login. Traefik
(bundled with k3s) routes them; cert-manager gets their certificates from Let's Encrypt and renews
them 30 days before they expire. Plain HTTP answers with a redirect to HTTPS. No other service has
a route, and on the login name only the endpoints a client needs do: the login form, the OAuth 2.0
and OpenID Connect endpoints and logout. auth-service's `/internal` API, `/actuator` and
`/v3/api-docs` share its port and answer 404 from outside.

### 3.1 A name

Both names must resolve to the node's public IP. Free options that work with Let's Encrypt:

- **DuckDNS** (`<name>.duckdns.org`) or **deSEC** (`<name>.dedyn.io`): sign in, claim a name, set its
  IP to the node's. Both are on the Public Suffix List, so Let's Encrypt counts your certificates
  apart from everyone else's.
- **A domain of your own:** A records for `api` and `login` (or a wildcard) to the node's IP.

Not sslip.io or nip.io: they work, but they aren't on the Public Suffix List, so every user shares one
weekly certificate limit, which may already be spent. (The local cluster uses sslip.io; its test
CA has no limits.)

Check from the laptop that both resolve before going on:

```bash
dig +short api.<domain> login.<domain>      # the node's IP, twice
```

### 3.2 cert-manager and the issuers

```bash
export KUBECONFIG=~/.kube/paylink-k3s       # with the tunnel open (section 1.4)
eval "$(deploy/scripts/k8s-tools.sh env)"
helm upgrade --install cert-manager oci://quay.io/jetstack/charts/cert-manager --version v1.21.3 \
  -n cert-manager --create-namespace --set crds.enabled=true --wait
helm upgrade --install edge deploy/helm/paylink-edge -f deploy/helm/environments/k3s/edge.yaml
kubectl get clusterissuer                    # letsencrypt-staging and letsencrypt, READY True
```

The edge chart also holds the HTTPS redirect (a Traefik middleware) and the NetworkPolicy that lets
Traefik reach cert-manager's challenge pods, which the namespace's default deny would otherwise
refuse.

### 3.3 The apps on the name

1. In `deploy/helm/environments/k3s/common.yaml`, set `domain:` to the name from 3.1. Keep
   `ingress.clusterIssuer: letsencrypt-staging` for now. Commit it: the name is public anyway.
2. Upgrade the apps with the k3s values, as in #125. The issuer (`PAYLINK_AUTH_ISSUER`) becomes
   `https://login.<domain>`, so every service restarts with it.
3. Wait for the staging certificates. A failure here costs nothing: staging's limits are generous.
   ```bash
   kubectl -n paylink get certificate          # api-gateway-tls and auth-service-tls, READY True
   kubectl -n paylink get challenges -o wide    # while waiting: the reason, if one is stuck
   ```
4. Set `ingress.clusterIssuer: letsencrypt`, commit, and upgrade again. Delete the two staging
   certificates' Secrets (`kubectl -n paylink delete secret api-gateway-tls auth-service-tls`)
   so cert-manager issues trusted ones now and doesn't wait for the staging ones to expire.

### 3.4 Checks

```bash
curl -sI http://api.<domain>/ | head -3              # 301 to https://api.<domain>/
curl -s https://login.<domain>/.well-known/openid-configuration | jq .issuer   # "https://login.<domain>"
curl -s -o /dev/null -w '%{http_code}\n' https://login.<domain>/internal/users   # 404
curl -s -o /dev/null -w '%{http_code}\n' https://login.<domain>/actuator/health  # 404
echo | openssl s_client -connect api.<domain>:443 -servername api.<domain> 2>/dev/null \
  | openssl x509 -noout -issuer -enddate             # Let's Encrypt, about 90 days out
```

Then the login from outside, as the web app does it (authorization code with PKCE): authorize, the
login form, the code, the token, and the gateway accepting the token. It needs a user: the ADMIN
from `paylink-auth-admin`, or a customer who signed up.

```bash
API=https://api.<domain> deploy/scripts/login-check.sh https://login.<domain> <username>
# asks for the password; ends with LOGIN OK, the token's issuer https://login.<domain>
```

cert-manager renews each certificate 30 days before it expires, by itself. To see it is doing so:
`kubectl -n paylink get certificate -o wide` shows the renewal time, and the Certificate's events
show each renewal.

## 4. Secrets, sealed into Git (#128)

The cluster's secrets are generated for it, encrypted with its Sealed Secrets controller's public key,
and committed: `deploy/sealed/k3s/`. Only that controller can open them. Nothing is copied from
`deploy/.env`. Day-to-day work (rotating, replacing the ADMIN, the controller's key) is in
[`docs/runbooks/secrets.md`](runbooks/secrets.md).

On a new node this comes before the apps and the data stores (Postgres takes its password when its
volume is first created): sections 1, then 4, then 2.2, then the charts (#125) and 3.

### 4.1 The controller, and its key kept safe

```bash
export KUBECONFIG=~/.kube/paylink-k3s       # with the tunnel open (section 1.4)
kubectl apply -f deploy/helm/namespace.yaml
kubectl apply -f deploy/cluster/support-rbac.yaml       # read-only support access (#130)
deploy/scripts/sealed-secrets.sh install
deploy/scripts/sealed-secrets.sh backup-key ~/sealing-key.yaml
```

Put `~/sealing-key.yaml` in your password manager (as an attached file), then `shred -u` it. Without it,
a rebuilt node can't open anything in `deploy/sealed/k3s/`. Rebuilding with it: the runbook,
"The controller's key".

### 4.2 Generate, seal, commit

```bash
deploy/scripts/sealed-secrets.sh cert k3s       # deploy/sealed/k3s/cert.pem: the public key
ADMIN_USERNAME=<your e-mail> deploy/scripts/sealed-secrets.sh generate k3s
```

`generate` shows two things once, then never again: the ADMIN's password and the backups'
encryption keys. Put both in your password manager before going on. Then:

```bash
git add deploy/sealed/k3s && git commit -m "Seal the k3s cluster's secrets"
deploy/scripts/sealed-secrets.sh apply k3s      # each file opened by the controller
```

### 4.3 Checks

```bash
kubectl -n paylink get sealedsecrets           # every one SYNCED True
kubectl -n paylink get secret paylink-db -o jsonpath='{.metadata.ownerReferences[0].kind}'   # SealedSecret
deploy/scripts/security-scan.sh secrets         # gitleaks: no leaks, the sealed files included
```

After the apps are installed (section 3.4), `login-check.sh` with the ADMIN from 4.2 shows the
generated signing key, client registration and database password all work.

Rehearsed on k3d, the whole flow on a fresh cluster (`CLUSTER=sealtest SECRETS=sealed
deploy/scripts/k3d-up.sh`, `docs/runbooks/local-cluster.md`): the regression suite passed on generated
secrets, then again after every secret was rotated.

## 5. Merging deploys: Argo CD (#129)

Argo CD runs everything on the cluster from the `deploy/k3s` branch. After CI publishes the images
of a commit on `main`, its "Deploy (tag commit)" job merges that commit into `deploy/k3s` and
commits `deploy/helm/environments/k3s/images.yaml`. Only the apps whose jar changed get the new tag
(`deploy/scripts/deploy-images.sh`). Argo CD sees the commit within about 90 s and rolls those apps
one pod at a time. A pod that never gets ready never takes traffic.

### 5.1 The branch rule and the deploy key (once, in GitHub)

Only the workflows may write to `deploy/*`: no person, no force push, no deletion. On a personal
repository GitHub doesn't offer the Actions app as a ruleset bypass, so the workflows push with a
deploy key, and the ruleset lets deploy keys past. The ruleset `deploy branches` (created 2026-12-16):

```bash
gh api -X POST repos/mawusikpodo/paylink-gh/rulesets --input - <<'JSON'
{"name": "deploy branches", "target": "branch", "enforcement": "active",
 "conditions": {"ref_name": {"include": ["refs/heads/deploy/*"], "exclude": []}},
 "bypass_actors": [{"actor_type": "DeployKey", "bypass_mode": "always"}],
 "rules": [{"type": "update"}, {"type": "deletion"}, {"type": "non_fast_forward"}]}
JSON
```

The deploy key, with write access. Its private half goes only into the secret `DEPLOY_BRANCH_KEY`,
which the `Deploy` and `Roll back` jobs use. Then it is shredded:

```bash
ssh-keygen -q -t ed25519 -N "" -C "paylink deploy/* (workflows only)" -f dk
gh api -X POST repos/mawusikpodo/paylink-gh/keys -f title="deploy branches (CI workflows)" \
  -f key="$(cat dk.pub)" -F read_only=false
gh secret set DEPLOY_BRANCH_KEY -R mawusikpodo/paylink-gh < dk
shred -u dk && rm dk.pub
```

Without the secret, the `Deploy` job fails with "Secret DEPLOY_BRANCH_KEY is missing"; the images
are still published. To replace the key: delete it under Settings → Deploy keys, then run the above.

### 5.2 Install

After sections 1, 4, 2.2 and 3 (Argo CD then takes over what those installed by hand):

```bash
export KUBECONFIG=~/.kube/paylink-k3s       # with the tunnel open (section 1.4)
deploy/scripts/argocd.sh install k3s
deploy/scripts/argocd.sh status             # every Application Synced and Healthy
```

`install` installs Argo CD (chart 10.20.12, Argo CD 3.6.6, without Dex, notifications or the
ApplicationSet controller) and one root Application, `paylink`. That one renders
`deploy/argocd/apps` from the branch: an Application per app, plus `paylink-data`, `paylink-edge`
and `paylink-secrets` (`deploy/sealed/k3s`). The data stores and secrets are never deleted with their
Application, and sealed secrets are never pruned.

The UI is not public: `deploy/scripts/argocd.sh ui`, then https://localhost:8443 as `admin` with
`deploy/scripts/argocd.sh password`.

### 5.3 Rolling back

| What went wrong | Do this |
| --- | --- |
| One app's new version misbehaves | Actions → "Roll back" → the app (the tag empty for the one before). Argo CD rolls it in within about 90 s. The app stays there until its code changes. |
| A chart or values change misbehaves | A revert PR on `main`; it deploys like any merge. |
| A deploy never gets ready | Nothing is down: the old pods keep serving. Fix forward, or roll back as above to clear the failed rollout. |

Don't push to `deploy/k3s` by hand, and don't use `argocd app rollback` or `kubectl edit`: Argo CD
puts any change it didn't make back, within seconds.

### 5.4 Checks

```bash
git log --first-parent --format='%h %s' origin/deploy/k3s | head    # the release history
deploy/scripts/argocd.sh status
STACK=k3s regression/run.sh                                         # once #132 points it at the node
```

Rehearsed on k3d with the published images (`docs/runbooks/local-cluster.md`, "Argo CD"): automated
sync and self-heal, a deploy that never got ready while traffic kept flowing, and rollbacks.
