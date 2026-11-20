#!/bin/sh
# Production deploy, run on the server from the directory that holds .env and the compose files.
#
#   IMAGE_TAG=<commit sha> sh scripts/deploy.sh   pull that commit's images from GHCR (the default)
#   BUILD_LOCAL=1 sh scripts/deploy.sh            build on this machine instead (GitHub outage)
#
# Either way the images end up tagged ":deployed", which is what docker-compose.prod.yml runs when
# IMAGE_TAG is unset, so later manual compose commands keep running the live version.
set -eu
cd "$(dirname "$0")/.."

if [ ! -f .env ]; then
  echo "Missing .env. Run scripts/vps-setup.sh (it generates one) or create it from .env.example." >&2
  exit 2
fi
if grep -q '^[^#]*__FILL_ME__' .env; then
  echo "Fill every __FILL_ME__ value in .env first:" >&2
  grep '^[^#]*__FILL_ME__' .env | cut -d= -f1 >&2
  exit 2
fi

# One deploy at a time on this server, whatever started it.
if command -v flock >/dev/null 2>&1; then
  exec 9>.deploy.lock
  if ! flock -n 9; then
    echo "Another deploy is running." >&2
    exit 1
  fi
fi

compose="docker compose --profile all -f docker-compose.yml -f docker-compose.prod.yml"
backup_root="${BACKUP_ROOT:-/var/backups/prestige-planner}"
ready_timeout="${READY_TIMEOUT_SECONDS:-600}"

if [ "${BUILD_LOCAL:-0}" = 1 ]; then
  tag="local-$(date -u +%Y%m%dT%H%M%SZ)"
else
  tag="${IMAGE_TAG:-}"
  case "$tag" in
    ''|*[!0-9a-f]*) echo "Set IMAGE_TAG to the commit SHA to deploy (lowercase hex)." >&2; exit 2 ;;
  esac
fi

echo "== Checking configuration"
IMAGE_TAG="$tag" $compose config --quiet

if [ "${BUILD_LOCAL:-0}" = 1 ]; then
  echo "== Building images on this server"
  $compose build --pull
else
  echo "== Pulling images for $tag"
  IMAGE_TAG="$tag" $compose pull --quiet
  for image in $(IMAGE_TAG="$tag" $compose config --images | grep ":$tag\$" | sort -u); do
    docker tag "$image" "${image%:"$tag"}:deployed"
  done
fi

# A new version may migrate the databases on start, so keep a way back. The first deploy has
# nothing to back up yet.
if [ -n "$($compose ps -q --status running core-postgres)" ]; then
  echo "== Backing up before the switch"
  sh scripts/backup-databases.sh "$backup_root/pre-deploy-$(date -u +%Y%m%dT%H%M%SZ)"
fi

echo "== Starting $tag"
$compose up -d --no-build --remove-orphans

echo "== Waiting for every service to be ready (up to ${ready_timeout}s)"
deadline=$(( $(date +%s) + ready_timeout ))
while :; do
  # One-shot jobs such as ai-migrate end as "exited"; only a non-zero exit counts against them.
  pending="$($compose ps -a --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' | awk -F'|' '
    $2 == "running" && ($3 == "" || $3 == "healthy") { next }
    $2 == "exited" && $4 == "0" { next }
    { printf "%s(%s%s) ", $1, $2, ($3 == "" ? "" : "/" $3) }')"
  if [ -z "$pending" ] && sh scripts/health-check.sh >/dev/null 2>&1; then
    break
  fi
  if [ "$(date +%s)" -ge "$deadline" ]; then
    echo "Deploy of $tag is not healthy after ${ready_timeout}s: ${pending:-gateway readiness failed}" >&2
    $compose ps -a >&2
    exit 1
  fi
  sleep 10
done

echo "$tag" > .deployed-tag
echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $tag" >> .deploy-history

echo "== Removing unused images older than 7 days"
docker image prune -af --filter "until=168h" >/dev/null

$compose ps
echo "Deployed $tag"
