# Restoring PayLink's databases from a backup

What to do when a database is lost or damaged, and how to practise it. Backups are made by the
`postgres-backup` CronJob (#126, chart `deploy/helm/paylink-data`). The restore is
`deploy/scripts/restore.sh`.

## What the backups are

| | |
| --- | --- |
| When | Every night at 01:30 Accra time (UTC). A night missed while the node was down runs when it is back, if within 6 hours |
| What | `pg_dump` (custom format, compressed) of every database: account, transfer, auth, onboarding, notification, momo, ghipss |
| Where | k3s: Oracle Object Storage, bucket from Secret `paylink-backup-store` (`docs/deploy.md`). k3d: the `backup-store` pod in the cluster |
| Encrypted | Yes, by rclone before upload, with the passphrase and salt in Secret `paylink-backup-crypt`. The bucket holds only ciphertext; a changed byte fails decryption |
| Kept | 14 days; older ones are deleted by the backup itself |
| Proof | Each backup's `MANIFEST` (sha256 per dump) and a fingerprint per database: row counts per table and, for `account_db`, every balance. Both are taken in the same snapshot `pg_dump` reads, so they describe exactly what is in the dump, even while transfers run |

**The passphrase is the backups.** Without `paylink-backup-crypt` no backup can be read, and the
Secret lives in the cluster that the backups are meant to outlive. Keep a copy outside it, in a
password manager. On k3s the sealed Secret's controller key must be backed up as well (#128).

```bash
kubectl -n paylink get secret paylink-backup-crypt -o jsonpath='{.data.passphrase}' | base64 -d; echo
kubectl -n paylink get secret paylink-backup-crypt -o jsonpath='{.data.salt}' | base64 -d; echo
```

## Is last night's backup there?

```bash
kubectl -n paylink get jobs -l app.kubernetes.io/name=postgres-backup     # the last 3 of each outcome
kubectl -n paylink logs job/<job> -c dump      # each database's size and time
kubectl -n paylink logs job/<job> -c upload    # uploaded, checked (cryptcheck), what is kept
kubectl -n paylink create job backup-now --from=cronjob/postgres-backup  # one now, e.g. before a risky change
```

A failed backup shows as a failed Job. Alerting on it arrives with monitoring (#130); until then, look.

## Practise: a drill (live data untouched)

```bash
deploy/scripts/restore.sh latest all
```

Every database is restored into `<db>_restore` beside the live one, checked, then dropped. Each
database is checked three ways:
1. the dump's sha256 against the MANIFEST;
2. the restored fingerprint against the one taken at backup time;
3. for `account_db`, the books:
   - every balance equals its credits minus its debits;
   - every balance equals its last entry's `balance_after`;
   - all balances sum to zero (double entry).

The output ends with `RESTORE OK` or `RESTORE FAILED` and lists every check that failed.
`KEEP=true` keeps the `_restore` databases for a look. Drop them afterwards: the next drill drops
them anyway. Run a drill after any change to the backup, and once a month (#133 records them).

## For real: replacing a live database

Restore the smallest thing that fixes the problem: one database, from the newest backup before the
damage. Each service owns one database, so the others keep running.

1. **Decide which backup.** `deploy/scripts/restore.sh` needs a stamp. To list the stamps, run a
   drill of the newest; its log names the backups that are kept (or read the store with rclone).
   Everything after that backup is lost for that database. Write down what that means (for
   `account_db`: postings since then) before going on.
2. **Stop the app that owns it, and keep it stopped.**
   ```bash
   kubectl -n paylink scale deploy/account-service --replicas=0
   ```
   From #129 on, Argo CD would scale it back: pause the application's sync first.
3. **Restore.** It checks the app is at 0 pods and asks you to type the database's name:
   ```bash
   deploy/scripts/restore.sh --replace 20261216T013000Z account_db
   ```
   The same three checks run on the replaced database; stop at `RESTORE FAILED`.
4. **Start the app.** Flyway sees the same migrations, so it changes nothing.
   ```bash
   kubectl -n paylink scale deploy/account-service --replicas=1
   ```
5. **Find what the lost window touched.** No job does this today. transfer-service's reconciliation
   (#58) looks only at transfers still in flight. account-service's nightly check compares balances
   with its own ledger, and after a restore those agree. For `account_db`, list the transfers that
   moved money after the backup but whose postings the restored ledger lacks. Every transfer past
   PENDING has posted its debit, so each id in the output is money the ledger no longer shows:
   ```bash
   since=2026-12-16T01:30:00Z   # the backup's stamp, as a time
   kubectl -n paylink exec postgres-0 -- sh -c "psql -U \$POSTGRES_USER -d transfer_db -At -c \"
     SELECT id FROM transfer WHERE status IN ('DEBITED','SENT','COMPLETED','REVERSED')
     AND updated_at >= '$since'\"" | sort > /tmp/moved.txt
   kubectl -n paylink exec postgres-0 -- sh -c "psql -U \$POSTGRES_USER -d account_db -At -c \"
     SELECT DISTINCT transfer_id FROM ledger_entry\"" | sort > /tmp/posted.txt
   comm -23 /tmp/moved.txt /tmp/posted.txt     # moved, but not in the restored ledger
   ```
   Re-posting them through account-service's internal postings API is safe: postings are idempotent
   by transfer id. But each one is a decision about a customer's money, so record each in the
   postmortem. A tool for this is a follow-up, not part of #126.
6. Write a postmortem (`docs/postmortems/`).

## Timings (from `docs/metrics.md`)

Measured on the local cluster with 2 million ledger entries (`account_db` 391 MB, a 41.6 MB dump):
the backup took 15 s and a drill of every database 15 s, of which `account_db` was 6 s. Measure
again on the k3s node once it has real data; its CPU is slower.

## When a restore fails

| Message | Meaning | Do |
| --- | --- | --- |
| `failed to authenticate decrypted block` | The stored file was changed or corrupted, or the passphrase is wrong | Try the previous night's backup; check `paylink-backup-crypt` against your saved copy |
| `sha256 does not match the MANIFEST` | The dump differs from what was written | Try another backup |
| `FINGERPRINT DIFFERS` | The restored data is not what was dumped | Don't use it. Keep `KEEP=true` output for the postmortem |
| `THE BOOKS DO NOT BALANCE` | The backup holds a ledger that was already wrong | Don't use it to replace. Compare with earlier backups to find when it went wrong |
| `Postgres is not reachable` | Postgres is down, or the job's NetworkPolicy label is missing | `kubectl -n paylink get pods postgres-0` |
| `<app> still runs` | `--replace` refuses while the app has pods | Step 2 |
