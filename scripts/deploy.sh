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

ready_timeout="${READY_TIMEOUT_SECONDS:-720}"
case "$ready_timeout" in
  ''|*[!0-9]*|0*) echo "READY_TIMEOUT_SECONDS must be a positive integer without leading zeros." >&2; exit 2 ;;
esac

if [ ! -f .env ]; then
  echo "Missing .env. Run scripts/vps-setup.sh (it generates one) or create it from .env.example." >&2
  exit 2
fi
if grep -q '^[^#]*__FILL_ME__' .env; then
  echo "Fill every __FILL_ME__ value in .env first:" >&2
  grep '^[^#]*__FILL_ME__' .env | cut -d= -f1 >&2
  exit 2
fi

# DEPLOY_DETACH=1 (what CI uses): run the deploy in its own session, so it still finishes - and
# rolls back if it has to - when the SSH connection that started it drops. This shell only
# streams the log and returns the deploy's exit code. Logs stay in .deploy-logs/ (last 20 kept).
if [ "${DEPLOY_DETACH:-0}" = 1 ]; then
  mkdir -p .deploy-logs
  run=".deploy-logs/$(date -u +%Y%m%dT%H%M%SZ)"
  : > "$run.log"
  DEPLOY_DETACH=0 setsid nohup sh -c 'sh scripts/deploy.sh; echo $? > "$1"' sh "$run.status" \
    >> "$run.log" 2>&1 < /dev/null &
  echo "== Deploy started in the background; log: $(pwd)/$run.log"
  # Print whatever the log gained since the last call.
  shown=0
  show_new() {
    size=$(wc -c < "$run.log")
    if [ "$size" -gt "$shown" ]; then
      tail -c "+$((shown + 1))" "$run.log" | head -c "$((size - shown))"
      shown=$size
    fi
  }
  # Six readiness waits per version, including a possible rollback, plus pull/backup time.
  give_up=$(( $(date +%s) + 2 * 6 * ready_timeout + 1800 ))
  while [ ! -s "$run.status" ]; do
    show_new
    if [ "$(date +%s)" -ge "$give_up" ]; then
      echo "Stopped waiting; the deploy may still be running. Check $run.log and .deployed-tag." >&2
      exit 4
    fi
    sleep 5
  done
  show_new
  ls -1t .deploy-logs/*.log 2>/dev/null | tail -n +21 | while read -r old; do rm -f "$old" "${old%.log}.status"; done
  exit "$(cat "$run.status")"
fi

# One deploy at a time on this server, whatever started it.
if command -v flock >/dev/null 2>&1; then
  exec 9>.deploy.lock
  if ! flock -n 9; then
    echo "Another deploy is running." >&2
    exit 1
  fi
fi

# The monitoring stack is in the same compose project, so --remove-orphans keeps it. It is started
# only after the switch has worked and is left out of the readiness check and the rollback: a broken
# Grafana must never take the application down with it.
compose="docker compose --profile all -f docker-compose.yml -f docker-compose.observability.yml -f docker-compose.prod.yml"
obs_services="$(awk '/^services:/ { s = 1; next } /^[^ #]/ { s = 0 } s && /^  [a-z0-9-]+:$/ { sub(/:$/, ""); print $1 }' docker-compose.observability.yml)"
backup_root="${BACKUP_ROOT:-/var/backups/prestige-planner}"

if [ "${BUILD_LOCAL:-0}" = 1 ]; then
  tag="local-$(date -u +%Y%m%dT%H%M%SZ)"
else
  tag="${IMAGE_TAG:-}"
  case "$tag" in
    ''|*[!0-9a-f]*) echo "Set IMAGE_TAG to the commit SHA to deploy (lowercase hex)." >&2; exit 2 ;;
  esac
fi

# The version that is live now; a failed switch goes back to it (AUTO_ROLLBACK=0 turns that off).
previous="$(cat .deployed-tag 2>/dev/null || true)"

echo "== Checking configuration"
IMAGE_TAG="$tag" $compose config --quiet
app_services="$($compose config --services | grep -vxF "$obs_services")"

# Images keep their own tag until the switch has worked. ":deployed" is moved only at the end,
# so a failed deploy never leaves it pointing at a broken version.
if [ "${BUILD_LOCAL:-0}" = 1 ]; then
  echo "== Building images on this server"
  IMAGE_TAG="$tag" $compose build --pull
else
  echo "== Pulling images for $tag"
  IMAGE_TAG="$tag" $compose pull --quiet $app_services
fi

# A new version may migrate the databases on start, so keep a way back. The first deploy has
# nothing to back up yet.
backup_dir=""
if [ -n "$($compose ps -q --status running core-postgres)" ]; then
  echo "== Backing up before the switch"
  backup_dir="$backup_root/pre-deploy-$(date -u +%Y%m%dT%H%M%SZ)"
  sh scripts/backup-databases.sh "$backup_dir"
fi

# Check the requested services, including any that Compose has not created yet.
# Only the migration job may exit successfully. Only the worker has no probe.
unready() {
  states="$($compose ps -a --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' "$@")" || return 1
  printf '%s\n' "$states" | awk -F'|' -v expected="$*" '
    $1 == "ai-migrate" { ready[$1] = ($2 == "exited" && $4 == "0"); next }
    $2 == "running" && ($3 == "healthy" || ($1 == "ai-worker" && $3 == "")) { ready[$1] = 1 }
    END {
      n = split(expected, services, " ")
      for (i = 1; i <= n; i++) if (!ready[services[i]]) printf "%s ", services[i]
    }'
}

# Poll infrastructure independently so an already-unhealthy Kafka can recover
# before Compose evaluates service_healthy for any application, also on rollback.
wait_ready() {
  scope=$1
  shift
  deadline=$(( $(date +%s) + ready_timeout ))
  last_pending=""
  while :; do
    pending="$(unready "$@")" || return 1
    if [ -z "$pending" ]; then
      if [ "$scope" = batch ] || sh scripts/health-check.sh >/dev/null 2>&1; then
        return 0
      fi
      pending="gateway readiness"
    fi
    if [ "$pending" != "$last_pending" ]; then
      echo "== Waiting for $pending"
      last_pending=$pending
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
      echo "Timed out after ${ready_timeout}s waiting for $pending" >&2
      return 1
    fi
    sleep 10
  done
}

start_batch() {
  echo "== Starting $*"
  $compose up -d --no-build "$@" || return 1
  wait_ready batch "$@"
}

# Keep dependency checks enabled. Reconcile the full project last to include
# order, chat, AI migration and workers, and any future app services.
start() (
  export IMAGE_TAG="$1"
  echo "== Starting $IMAGE_TAG"
  start_batch core-postgres payment-postgres ai-postgres redis minio kafka || return 1
  start_batch auth-service user-service || return 1
  start_batch ticket-service marketplace-service || return 1
  start_batch event-service notification-service || return 1
  # PayOS calls back through the gateway during webhook registration. Start
  # both together so payment readiness can recover even on a cold start.
  start_batch gateway-service payment-service || return 1
  echo "== Starting remaining services and checking the gateway"
  $compose up -d --no-build --remove-orphans $app_services || return 1
  wait_ready all $app_services
)

# Diagnostics are best effort. Never let a missing container or failed probe
# inspection prevent rollback. Inspect only health data, never the environment.
report_failure() {
  pending="$(unready $app_services)" || pending="$app_services"
  echo "Deploy of $1 failed. Not ready: ${pending:-gateway readiness}" >&2
  $compose ps -a >&2 || true
  for service in ${pending:-gateway-service}; do
    id="$($compose ps -a -q "$service")" || continue
    [ -n "$id" ] || continue
    echo "---- healthcheck history of $service" >&2
    docker inspect --format '{{json .State.Health}}' "$id" >&2 || true
    echo "---- last log lines of $service" >&2
    $compose logs --no-color --tail 40 "$service" >&2 || true
  done
}

if ! start "$tag"; then
  report_failure "$tag"
  if [ "${AUTO_ROLLBACK:-1}" = 1 ] && [ -n "$previous" ] && [ "$previous" != "$tag" ]; then
    echo "== Rolling back to $previous" >&2
    if start "$previous"; then
      echo "Rolled back to $previous; $tag is NOT deployed." >&2
      echo "Only the code went back. Migrations that $tag applied stay in the databases;" >&2
      echo "the backup taken before the switch is ${backup_dir:-missing (first deploy)}." >&2
      exit 1
    fi
    report_failure "$previous"
    echo "Rollback to $previous failed as well; the server needs a fix by hand." >&2
    exit 3
  fi
  exit 1
fi

for image in $(IMAGE_TAG="$tag" $compose config --images | grep ":$tag\$" | sort -u); do
  docker tag "$image" "${image%:"$tag"}:deployed"
done
echo "$tag" > .deployed-tag
echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $tag" >> .deploy-history

# Grafana is reached only through an SSH tunnel: ssh -L 3000:localhost:3000 <user>@<server>.
if grep -q '^GRAFANA_ADMIN_PASSWORD=..*' .env; then
  echo "== Starting monitoring (Prometheus, Loki, Tempo, Grafana)"
  if ! MONITORING_RESTART_POLICY=unless-stopped $compose up -d --no-build --no-deps $obs_services; then
    echo "WARNING: the monitoring stack did not start; $tag is deployed and serving anyway." >&2
  fi
else
  echo "WARNING: monitoring skipped - set GRAFANA_ADMIN_PASSWORD in .env to start it." >&2
fi

echo "== Removing unused images older than 7 days"
docker image prune -af --filter "until=168h" >/dev/null

$compose ps
echo "Deployed $tag"
