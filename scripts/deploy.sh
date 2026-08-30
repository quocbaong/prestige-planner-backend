#!/bin/sh
set -eu

if [ ! -f .env ]; then
  echo "Missing .env. Copy .env.example and set production secrets first." >&2
  exit 2
fi

docker compose --profile all -f docker-compose.yml -f docker-compose.prod.yml config --quiet
docker compose --profile all -f docker-compose.yml -f docker-compose.prod.yml build --pull
docker compose --profile all -f docker-compose.yml -f docker-compose.prod.yml up -d --remove-orphans
docker compose --profile all -f docker-compose.yml -f docker-compose.prod.yml ps
