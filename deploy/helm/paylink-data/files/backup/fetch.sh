#!/bin/sh
# A restore, part 1 (#126): download and decrypt one backup into /restore. BACKUP_STAMP is a
# backup's folder name, or "latest".
set -eu
. /scripts/rclone-env.sh
stamp=$BACKUP_STAMP
[ "$stamp" = latest ] && stamp=$(rclone lsf backups: --dirs-only | sort | tail -1 | tr -d /)
[ -n "$stamp" ] || { echo "No backups found" >&2; exit 1; }
start=$(date +%s)
rclone copy "backups:$stamp" /restore
echo "$stamp" > /restore/STAMP
echo "Fetched and decrypted $stamp in $(( $(date +%s) - start ))s: $(du -sh /restore | cut -f1)"
