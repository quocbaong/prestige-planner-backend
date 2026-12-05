#!/bin/sh
# One-time server preparation for Ubuntu 24.04. Run as root from /opt/prestige-planner after
# copying docker-compose*.yml, init-databases.sh, scripts/ and deploy/ there:
#
#   DEPLOY_PUBKEY="ssh-ed25519 AAAA... github-deploy" sh scripts/vps-setup.sh
#
# Safe to run again: every step checks what is already there. It never overwrites an existing
# .env, and it backs up an existing Caddyfile before replacing it.
set -eu

APP_DIR=/opt/prestige-planner
WEB_ROOT=/srv/prestige-planner/frontend
BACKUP_ROOT=/var/backups/prestige-planner
DEPLOY_USER="${DEPLOY_USER:-deploy}"
APP_DOMAIN=prestigeplanner.id.vn
FILES_DOMAIN="files.$APP_DOMAIN"

log() { printf '\n== %s\n' "$*"; }
die() { echo "ERROR: $*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "run as root"
# shellcheck disable=SC1091
. /etc/os-release
[ "$ID" = ubuntu ] || die "written for Ubuntu 24.04, found $PRETTY_NAME"
[ "$(cd "$(dirname "$0")/.." && pwd -P)" = "$APP_DIR" ] || die "copy the files to $APP_DIR and run scripts/vps-setup.sh from there"
cd "$APP_DIR"
for required in deploy/Caddyfile docker-compose.yml docker-compose.prod.yml scripts/deploy.sh; do
  [ -f "$required" ] || die "$required is missing in $APP_DIR"
done

export DEBIAN_FRONTEND=noninteractive

install_packages() {
  log "Base packages"
  apt-get update -q
  apt-get install -y -q ca-certificates curl gnupg ufw cron rclone unattended-upgrades openssl

  if ! command -v docker >/dev/null 2>&1; then
    log "Docker Engine (official repository)"
    install -m 0755 -d /etc/apt/keyrings
    curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
    chmod a+r /etc/apt/keyrings/docker.asc
    echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $VERSION_CODENAME stable" \
      > /etc/apt/sources.list.d/docker.list
    apt-get update -q
    apt-get install -y -q docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
  fi

  if ! command -v caddy >/dev/null 2>&1; then
    log "Caddy (official repository)"
    curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/gpg.key | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt > /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -q
    apt-get install -y -q caddy
  fi
}

configure_docker() {
  # Without a cap, container logs grow until the disk is full.
  if [ ! -f /etc/docker/daemon.json ]; then
    log "Docker log rotation"
    mkdir -p /etc/docker
    printf '{\n  "log-driver": "json-file",\n  "log-opts": { "max-size": "20m", "max-file": "5" }\n}\n' > /etc/docker/daemon.json
    systemctl restart docker
  else
    log "Docker: /etc/docker/daemon.json already exists, left unchanged"
  fi
  systemctl enable --now docker
}

configure_swap() {
  if [ -z "$(swapon --show --noheadings)" ]; then
    log "Swap 4 GB"
    fallocate -l 4G /swapfile
    chmod 600 /swapfile
    mkswap /swapfile
    swapon /swapfile
    grep -q '^/swapfile ' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
  fi
  echo 'vm.swappiness=10' > /etc/sysctl.d/99-prestige-swap.conf
  sysctl -q -p /etc/sysctl.d/99-prestige-swap.conf
}

configure_firewall() {
  log "Firewall: only SSH, HTTP and HTTPS"
  # The compose stack publishes only on 127.0.0.1, so Docker's own iptables rules open nothing.
  ufw allow OpenSSH
  ufw allow 80/tcp
  ufw allow 443/tcp
  ufw allow 443/udp
  ufw --force enable
}

configure_updates() {
  log "Automatic security updates"
  printf 'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";\n' \
    > /etc/apt/apt.conf.d/20auto-upgrades
}

configure_user() {
  log "Deploy user '$DEPLOY_USER'"
  id "$DEPLOY_USER" >/dev/null 2>&1 || useradd --create-home --shell /bin/bash "$DEPLOY_USER"
  usermod -aG docker "$DEPLOY_USER"
  home="$(getent passwd "$DEPLOY_USER" | cut -d: -f6)"
  install -d -m 700 -o "$DEPLOY_USER" -g "$DEPLOY_USER" "$home/.ssh"
  touch "$home/.ssh/authorized_keys"
  if [ -n "${DEPLOY_PUBKEY:-}" ] && ! grep -qxF "$DEPLOY_PUBKEY" "$home/.ssh/authorized_keys"; then
    echo "$DEPLOY_PUBKEY" >> "$home/.ssh/authorized_keys"
    echo "Added the GitHub Actions public key."
  fi
  chown "$DEPLOY_USER:$DEPLOY_USER" "$home/.ssh/authorized_keys"
  chmod 600 "$home/.ssh/authorized_keys"

  install -d -o "$DEPLOY_USER" -g "$DEPLOY_USER" "$APP_DIR" "$WEB_ROOT" "$WEB_ROOT/releases"
  install -d -m 700 -o "$DEPLOY_USER" -g "$DEPLOY_USER" "$BACKUP_ROOT"
  chown -R "$DEPLOY_USER:$DEPLOY_USER" "$APP_DIR"
}

# Random values contain only [0-9a-f] or base64, so they are safe in .env, URLs and YAML.
hex() { openssl rand -hex "$1"; }
key32() { openssl rand -base64 32; }

write_env() {
  if [ -f .env ]; then
    log ".env already exists, left unchanged"
    return
  fi
  log "Creating .env with generated secrets"
  # Created 600 first, so the secrets are never readable by others, not even for a moment.
  install -m 600 -o "$DEPLOY_USER" -g "$DEPLOY_USER" /dev/null .env
  cat >> .env <<EOF
# Production settings. Generated by scripts/vps-setup.sh on $(date -u +%Y-%m-%d).
# Replace every __FILL_ME__ before the first deploy; scripts/deploy.sh refuses to run while any remain.
# Keep a copy of this file OUTSIDE the server: the database passwords and the AI keys are needed
# to restore a backup, and data encrypted with a lost AI key cannot be read again.

# --- Generated: database passwords and internal tokens (do not change after the first start) ---
CORE_DB_PASSWORD=$(hex 24)
AUTH_DB_PASSWORD=$(hex 24)
USER_DB_PASSWORD=$(hex 24)
EVENT_DB_PASSWORD=$(hex 24)
TICKET_DB_PASSWORD=$(hex 24)
ORDER_DB_PASSWORD=$(hex 24)
CHAT_DB_PASSWORD=$(hex 24)
NOTIFICATION_DB_PASSWORD=$(hex 24)
PAYMENT_DB_PASSWORD=$(hex 24)
AI_DB_PASSWORD=$(hex 24)
REDIS_PASSWORD=$(hex 24)
GRAFANA_ADMIN_PASSWORD=$(hex 16)
NOTIFICATION_INTERNAL_TOKEN=$(hex 32)
EVENT_COMPATIBILITY_TOKEN=$(hex 32)
TICKET_COMPATIBILITY_TOKEN=$(hex 32)
PAYMENT_SERVICE_TOKEN=$(hex 32)
CHAT_MARKETPLACE_INTERNAL_TOKEN=$(hex 32)
SERVICE_CLIENT_SECRET_AI_SERVICE=$(hex 32)
SERVICE_CLIENT_SECRET_CHAT_SERVICE=$(hex 32)
SERVICE_CLIENT_SECRET_TICKET_SERVICE=$(hex 32)
SERVICE_CLIENT_SECRET_ORDER_SERVICE=$(hex 32)
SERVICE_CLIENT_SECRET_EVENT_SERVICE=$(hex 32)
# Signs check-in QR codes and guest ticket links; changing it invalidates every link already emailed.
TICKET_QR_SECRET=$(hex 32)
# Also the MinIO root user and password.
STORAGE_S3_ACCESS_KEY=pp$(hex 10)
STORAGE_S3_SECRET_KEY=$(hex 24)
# AES-256-GCM keys: base64 of 32 random bytes.
AI_KNOWLEDGE_ENCRYPTION_KEY=$(key32)
AI_RESULT_ENCRYPTION_KEY=$(key32)

# --- Domain ---
FRONTEND_URL=https://$APP_DOMAIN
GATEWAY_CORS_ALLOWED_ORIGINS=https://$APP_DOMAIN
STORAGE_S3_PUBLIC_ENDPOINT=https://$FILES_DOMAIN

# --- Payments (PayOS production keys) ---
PAYMENT_PROVIDER=PAYOS
PAYOS_CLIENT_ID=__FILL_ME__
PAYOS_API_KEY=__FILL_ME__
PAYOS_CHECKSUM_KEY=__FILL_ME__
PAYOS_WEBHOOK_URL=https://$APP_DOMAIN/api/v1/payments/webhooks/PAYOS
PAYOS_RETURN_URL=https://$APP_DOMAIN/payment-result?status=success
PAYOS_CANCEL_URL=https://$APP_DOMAIN/payment-result?status=cancel
PAYOS_BOOKING_RETURN_URL=https://$APP_DOMAIN/organizer/services/booking-payment-result?status=success
PAYOS_BOOKING_CANCEL_URL=https://$APP_DOMAIN/organizer/services/booking-payment-result?status=cancel

# --- Mail (STARTTLS, usually port 587) ---
SMTP_HOST=__FILL_ME__
SMTP_PORT=587
SMTP_USER=__FILL_ME__
SMTP_PASS=__FILL_ME__
EMAIL_FROM=__FILL_ME__

# --- Sign-in ---
GOOGLE_CLIENT_ID=__FILL_ME__
# Creates the first ADMIN on start. After that admin can log in, empty both and redeploy.
ADMIN_BOOTSTRAP_EMAIL=__FILL_ME__
ADMIN_BOOTSTRAP_PASSWORD=__FILL_ME__

# --- AI (off until the keys are in). To turn it on: set the keys, then set the flags you want
# and ROUTE_AI_SERVICE_ENABLED to true. ---
DEEPSEEK_API_KEY=
GEMINI_API_KEY=
AI_DAILY_COST_LIMIT=5
AI_ENABLED=false
AI_CHAT_ENABLED=false
AI_RAG_ENABLED=false
AI_KNOWLEDGE_ENABLED=false
AI_KNOWLEDGE_SELF_REVIEW_ENABLED=false
ROUTE_AI_SERVICE_ENABLED=false
EOF
}

configure_caddy() {
  log "Caddy configuration"
  if [ -f /etc/caddy/Caddyfile ] && ! cmp -s deploy/Caddyfile /etc/caddy/Caddyfile; then
    backup="/etc/caddy/Caddyfile.bak-$(date -u +%Y%m%dT%H%M%SZ)"
    cp /etc/caddy/Caddyfile "$backup"
    echo "Previous Caddyfile saved as $backup"
  fi
  install -m 644 deploy/Caddyfile /etc/caddy/Caddyfile
  caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
  # Caddy (user caddy) must be able to read the frontend files.
  chmod 755 /srv /srv/prestige-planner "$WEB_ROOT"
  systemctl enable caddy
  systemctl reload caddy || systemctl restart caddy
}

configure_backup_cron() {
  # Ubuntu's cron has no CRON_TZ: the time below is in the server's own time zone, and providers
  # ship either UTC or Vietnam time. Pin the zone so 02:30 means 02:30 in Vietnam on every server.
  # Containers keep their own clock and the deploy/backup scripts use UTC, so nothing else moves.
  timedatectl set-timezone Asia/Ho_Chi_Minh
  log "Daily off-site backup at 02:30 Vietnam time"
  touch /var/log/prestige-planner-backup.log
  chown "$DEPLOY_USER:$DEPLOY_USER" /var/log/prestige-planner-backup.log
  cat > /etc/cron.d/prestige-planner-backup <<EOF
30 2 * * * $DEPLOY_USER cd $APP_DIR && sh scripts/offsite-backup.sh >> /var/log/prestige-planner-backup.log 2>&1
EOF
  chmod 644 /etc/cron.d/prestige-planner-backup
  printf '/var/log/prestige-planner-backup.log {\n  weekly\n  rotate 8\n  compress\n  missingok\n  notifempty\n}\n' \
    > /etc/logrotate.d/prestige-planner-backup
}

install_packages
configure_docker
configure_swap
configure_firewall
configure_updates
configure_user
write_env
configure_caddy
configure_backup_cron

remaining="$(grep -c '^[^#]*__FILL_ME__' .env || true)"
cat <<EOF

== Done. Next steps:
  1. Fill the $remaining __FILL_ME__ value(s):   nano $APP_DIR/.env
     and save a copy of .env somewhere off this server.
  2. As $DEPLOY_USER, log in to GHCR with a classic token that has read:packages:
       su - $DEPLOY_USER -c 'docker login ghcr.io -u <github user>'
  3. As $DEPLOY_USER, connect Google Drive (remote name "gdrive"):
       su - $DEPLOY_USER -c 'rclone config'
  4. Run the "Deploy backend" workflow, then "Deploy frontend".
EOF
