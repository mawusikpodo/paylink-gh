#!/usr/bin/env bash
# Hardens a fresh Ubuntu 24.04 host and installs single-node k3s for PayLink (ADR 006, #124).
# Run on the host, from the repo's deploy/cluster directory copied there (docs/deploy.md):
#
#   sudo ADMIN_CIDR=203.0.113.7/32 ./bootstrap-node.sh
#
# ADMIN_CIDR is where SSH may come from: your own address, as narrow as you can make it. The script
# refuses to run if the SSH connection it runs over would not be allowed, so it cannot lock you out.
# Safe to run again: each step checks or overwrites its own files.
#
# What it does: Ubuntu's updates and unattended security upgrades; SSH by key only, no root login;
# a firewall open only to 22 (ADMIN_CIDR), 80 and 443; the kernel settings the kubelet expects; k3s
# at a pinned version with k3s-config.yaml. The API server (6443) stays closed: kubectl uses an SSH
# tunnel (deploy/scripts/k3s-kubeconfig.sh).
set -euo pipefail

K3S_VERSION=${K3S_VERSION:-v1.37.3+k3s1}
here=$(cd "$(dirname "$0")" && pwd)
log() { echo "[bootstrap] $*"; }

[[ $(id -u) == 0 ]] || { echo "Run with sudo" >&2; exit 2; }
[[ -n ${ADMIN_CIDR:-} ]] || { echo "Set ADMIN_CIDR, e.g. ADMIN_CIDR=203.0.113.7/32" >&2; exit 2; }
. /etc/os-release
[[ $ID == ubuntu && $VERSION_ID == 24.04 ]] || { echo "Written for Ubuntu 24.04, found $PRETTY_NAME" >&2; exit 2; }
[[ -f $here/k3s-config.yaml ]] || { echo "k3s-config.yaml must sit beside this script" >&2; exit 2; }
[[ -f $here/audit-policy.yaml ]] || { echo "audit-policy.yaml must sit beside this script" >&2; exit 2; }

# --- Lock-out guard ------------------------------------------------------------------------------
# sudo drops SSH_CLIENT, and Ubuntu 24.04 no longer records logins where `who` looks. The shell
# that ran sudo still has it: walk up the process tree to the nearest one that does.
client=${SSH_CLIENT:-}
pid=$$
while [[ -z $client && $pid -gt 1 ]]; do
  pid=$(awk '/^PPid:/{print $2}' "/proc/$pid/status")
  client=$(tr '\0' '\n' < "/proc/$pid/environ" 2>/dev/null | sed -n 's/^SSH_CLIENT=//p')
done
client=${client%% *}
if [[ -z $client ]]; then
  [[ ${ALLOW_NO_SSH:-} == 1 ]] || { echo "Not over SSH? Set ALLOW_NO_SSH=1 to run from a console" >&2; exit 2; }
else
  python3 - "$client" "$ADMIN_CIDR" <<'EOF' || { echo "Your SSH connection comes from $client, outside ADMIN_CIDR=$ADMIN_CIDR: the firewall would lock you out" >&2; exit 2; }
import ipaddress, sys
sys.exit(0 if ipaddress.ip_address(sys.argv[1]) in ipaddress.ip_network(sys.argv[2], strict=False) else 1)
EOF
  log "SSH client $client is inside ADMIN_CIDR $ADMIN_CIDR"
fi

# --- Updates -------------------------------------------------------------------------------------
export DEBIAN_FRONTEND=noninteractive
log "Applying Ubuntu's updates"
apt-get update -q
apt-get -y -q upgrade
apt-get -y -q install unattended-upgrades ufw curl ca-certificates python3
cat > /etc/apt/apt.conf.d/20auto-upgrades <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
APT::Periodic::AutocleanInterval "7";
EOF
# Kernel and glibc fixes need a reboot. One node means a few minutes' outage, at a quiet hour.
cat > /etc/apt/apt.conf.d/52paylink-unattended <<'EOF'
Unattended-Upgrade::Automatic-Reboot "true";
Unattended-Upgrade::Automatic-Reboot-Time "03:30";
Unattended-Upgrade::Remove-Unused-Dependencies "true";
EOF

# --- SSH -----------------------------------------------------------------------------------------
log "SSH: keys only, no root login"
cat > /etc/ssh/sshd_config.d/10-paylink.conf <<'EOF'
# bootstrap-node.sh (#124)
PermitRootLogin no
PasswordAuthentication no
KbdInteractiveAuthentication no
PubkeyAuthentication yes
AuthenticationMethods publickey
MaxAuthTries 3
X11Forwarding no
# kubectl reaches the API server through a local forward (k3s-kubeconfig.sh); nothing else.
AllowTcpForwarding local
AllowAgentForwarding no
EOF
sshd -t
# Ubuntu 24.04 starts sshd from a socket; this reloads it if it is running and starts it if not.
systemctl try-reload-or-restart ssh

# --- Firewall ------------------------------------------------------------------------------------
# Oracle's Ubuntu images ship their own iptables rules (netfilter-persistent, /etc/iptables), which
# reject everything but 22 and would fight both ufw and k3s. ufw replaces them. Their one rule worth
# keeping stops anyone but root reaching the instance metadata service (169.254.169.254), which
# hands out the instance's credentials; the pod rule below takes its place for containers.
if dpkg -s netfilter-persistent >/dev/null 2>&1; then
  log "Removing the image's netfilter-persistent rules in favour of ufw"
  mkdir -p /root/iptables-backup
  cp -a /etc/iptables/. /root/iptables-backup/ 2>/dev/null || true
  apt-get -y -q purge netfilter-persistent iptables-persistent
  iptables -P INPUT ACCEPT; iptables -P FORWARD ACCEPT; iptables -F; iptables -X
fi
log "Firewall: 22 from $ADMIN_CIDR, 80 and 443 from anywhere"
ufw --force reset > /dev/null
ufw default deny incoming
ufw default allow outgoing
# k3s's pods and services talk to each other and to the node (k3s's ufw guidance).
ufw default allow routed
ufw allow from "$ADMIN_CIDR" to any port 22 proto tcp comment 'SSH, admin only'
ufw allow 80/tcp comment 'HTTP, redirects to HTTPS (#127)'
ufw allow 443/tcp comment 'HTTPS'
# Before the allows: no pod reaches the metadata service or other link-local addresses.
ufw route deny from 10.42.0.0/16 to 169.254.0.0/16 comment 'pods: no instance metadata'
ufw allow from 10.42.0.0/16 to any comment 'k3s pods'
ufw allow from 10.43.0.0/16 to any comment 'k3s services'
ufw --force enable
ufw status verbose

# --- Kernel settings the kubelet expects (protect-kernel-defaults) -------------------------------
cat > /etc/sysctl.d/90-kubelet.conf <<'EOF'
vm.panic_on_oom=0
vm.overcommit_memory=1
kernel.panic=10
kernel.panic_on_oops=1
kernel.keys.root_maxkeys=1000000
kernel.keys.root_maxbytes=25000000
EOF
sysctl -q --system

# --- k3s -----------------------------------------------------------------------------------------
mkdir -p /etc/rancher/k3s
install -m 600 "$here/k3s-config.yaml" /etc/rancher/k3s/config.yaml
# The API server's audit policy (#130); its log is root's only, under /var/lib/rancher/k3s/server/logs.
install -m 600 "$here/audit-policy.yaml" /etc/rancher/k3s/audit-policy.yaml
installed=$(k3s --version 2>/dev/null | awk 'NR==1{print $3}' || true)
if [[ $installed != "$K3S_VERSION" ]]; then
  log "Installing k3s $K3S_VERSION (was: ${installed:-none})"
  # The installer from the release's own tag, not get.k3s.io's latest; it checks the binary's SHA-256.
  curl -fsSL --retry 3 "https://raw.githubusercontent.com/k3s-io/k3s/$K3S_VERSION/install.sh" -o /tmp/k3s-install.sh
  INSTALL_K3S_VERSION=$K3S_VERSION sh /tmp/k3s-install.sh
else
  log "k3s $K3S_VERSION already installed; restarting it to apply the config"
  systemctl restart k3s
fi

log "Waiting for the node to be Ready"
for _ in $(seq 1 60); do
  k3s kubectl get node paylink-k3s 2>/dev/null | grep -q ' Ready ' && break
  sleep 5
done
k3s kubectl get node -o wide
# Traefik comes from a Helm job k3s runs after it starts: its Deployment appears a minute or so later.
for d in coredns metrics-server traefik; do
  for _ in $(seq 1 60); do
    k3s kubectl -n kube-system get deploy "$d" >/dev/null 2>&1 && break
    sleep 5
  done
  k3s kubectl -n kube-system rollout status "deploy/$d" --timeout=300s
done
k3s secrets-encrypt status | grep -i 'encryption status'
log "Done. On your laptop: deploy/scripts/k3s-kubeconfig.sh <user>@<host>"
