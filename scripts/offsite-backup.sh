#!/bin/sh
# Daily backup, run by cron as the deploy user (installed by scripts/vps-setup.sh):
# dump the databases and MinIO, copy them to Google Drive with rclone, then drop old copies.
# A backup that never leaves the server is not a disaster-recovery copy, so a failed upload
# fails the whole run.
set -eu
cd "$(dirname "$0")/.."

root="${BACKUP_ROOT:-/var/backups/prestige-planner}"
remote="${BACKUP_REMOTE:-gdrive:prestige-planner-backups}"
keep_local_days="${BACKUP_KEEP_LOCAL_DAYS:-7}"
keep_remote_days="${BACKUP_KEEP_REMOTE_DAYS:-30}"

echo "== $(date -u +%Y-%m-%dT%H:%M:%SZ) backup start"

# Fail before dumping anything if the Drive remote was never configured.
if ! rclone lsd "${remote%%:*}:" >/dev/null 2>&1; then
  echo "rclone remote '${remote%%:*}' is not configured or not reachable; run 'rclone config' as $(id -un)." >&2
  exit 1
fi

name="daily-$(date -u +%Y%m%dT%H%M%SZ)"
sh scripts/backup-databases.sh "$root/$name"

echo "== Uploading to $remote/$name"
rclone copy "$root/$name" "$remote/$name"

echo "== Removing local backups older than $keep_local_days days"
find "$root" -mindepth 1 -maxdepth 1 -type d \( -name 'daily-*' -o -name 'pre-deploy-*' \) \
  -mtime +"$keep_local_days" -print -exec rm -rf {} +

echo "== Removing Drive backups older than $keep_remote_days days"
rclone delete "$remote" --min-age "${keep_remote_days}d"
rclone rmdirs "$remote" --leave-root

echo "== $(date -u +%Y-%m-%dT%H:%M:%SZ) backup done: $name"
