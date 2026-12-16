#!/bin/sh
set -eu

gateway_url="${GATEWAY_HEALTH_URL:-http://127.0.0.1:8080/actuator/health/readiness}"
curl --fail --silent --show-error --max-time 10 "$gateway_url"
echo
