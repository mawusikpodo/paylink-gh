# rclone's remotes, from the pod's environment (#126). Sourced by upload.sh and fetch.sh.
# store: the bucket, over S3. backups: rclone crypt inside it, so the provider only ever holds
# ciphertext. File names stay readable (dates and database names are not secret); contents do not.
export HOME=/tmp RCLONE_CONFIG=/tmp/rclone.conf
: > "$RCLONE_CONFIG"   # empty: the remotes are all in the environment
export RCLONE_CONFIG_STORE_TYPE=s3 RCLONE_CONFIG_STORE_PROVIDER=Other
export RCLONE_CONFIG_STORE_ENDPOINT="$BACKUP_ENDPOINT" RCLONE_CONFIG_STORE_REGION="$BACKUP_REGION"
export RCLONE_CONFIG_STORE_ACCESS_KEY_ID="$BACKUP_ACCESS_KEY_ID"
export RCLONE_CONFIG_STORE_SECRET_ACCESS_KEY="$BACKUP_SECRET_ACCESS_KEY"
export RCLONE_CONFIG_STORE_FORCE_PATH_STYLE=true
# The bucket exists already (docs/deploy.md): the backup's keys may write objects, not make buckets.
export RCLONE_CONFIG_STORE_NO_CHECK_BUCKET=true
export RCLONE_CONFIG_BACKUPS_TYPE=crypt
export RCLONE_CONFIG_BACKUPS_REMOTE="store:$BACKUP_BUCKET/paylink"
export RCLONE_CONFIG_BACKUPS_FILENAME_ENCRYPTION=off RCLONE_CONFIG_BACKUPS_DIRECTORY_NAME_ENCRYPTION=false
RCLONE_CONFIG_BACKUPS_PASSWORD=$(rclone obscure "$BACKUP_PASSPHRASE")
RCLONE_CONFIG_BACKUPS_PASSWORD2=$(rclone obscure "$BACKUP_SALT")
export RCLONE_CONFIG_BACKUPS_PASSWORD RCLONE_CONFIG_BACKUPS_PASSWORD2
