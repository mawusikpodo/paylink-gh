# Sealed secrets

One directory per cluster: `k3s/` (made when the node exists, `docs/deploy.md` section 4).

Each `<secret>.yaml` is a SealedSecret: the values are encrypted with that cluster's public key
(`cert.pem`), and only its Sealed Secrets controller can open them. Safe to read and commit, useless
anywhere else. Make and change them only with `deploy/scripts/sealed-secrets.sh`;
`docs/runbooks/secrets.md` says how.

`k3d-*/` directories are local test clusters' and are not committed: a new cluster has a new key.
