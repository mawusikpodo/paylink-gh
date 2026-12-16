#!/bin/sh
# The nightly backup, part 2 (#126): encrypt the folder dump.sh wrote and upload it, then delete
# backups older than the retention. Runs in the rclone image; remotes come from the environment:
# "store" is the S3-compatible bucket (Oracle Object Storage on k3s), "backups" encrypts into it.
set -eu
. /scripts/rclone-env.sh
stamp=$(cat /backup/STAMP)
rclone copy "/backup/$stamp" "backups:$stamp"
# What arrived must be what was written: rclone decrypts and compares checksums.
rclone cryptcheck "/backup/$stamp" "backups:$stamp"
echo "Uploaded $stamp (encrypted) to $BACKUP_BUCKET"
rclone delete backups: --min-age "${BACKUP_RETENTION_DAYS}d"
rclone rmdirs backups: --leave-root
echo "Kept (${BACKUP_RETENTION_DAYS} days):"
rclone lsf backups: --dirs-only | sort
