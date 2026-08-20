$ErrorActionPreference = 'Stop'
$topics = @(
  'prestige-planner.order-created.events.v1',
  'prestige-planner.order-created.events.v1.dlq',
  'prestige-planner.identity.user.events.v1',
  'prestige-planner.identity.user.events.v1.dlq',
  'prestige-planner.event.events.v1',
  'prestige-planner.event.events.v1.dlq',
  'prestige-planner.analytics.events.v1',
  'prestige-planner.analytics.events.v1.dlq'
)
foreach ($topic in $topics) {
  docker compose --profile all exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create --if-not-exists --topic $topic --partitions 3 --replication-factor 1
}
Write-Output 'PASS: required platform topics created'
