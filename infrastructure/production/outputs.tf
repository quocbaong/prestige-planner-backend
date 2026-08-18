output "gateway_https_dns" { value = aws_lb.gateway.dns_name }
output "core_write_endpoint" { value = aws_db_instance.core_primary.address }
output "core_read_endpoint" { value = aws_db_instance.core_read_replica.address }
output "payment_write_endpoint" { value = aws_db_instance.payment_primary.address }
output "payment_read_endpoint" { value = aws_db_instance.payment_read_replica.address }
output "kafka_bootstrap_brokers_tls" { value = aws_msk_cluster.events.bootstrap_brokers_tls }
output "redis_primary_endpoint" { value = aws_elasticache_replication_group.redis.primary_endpoint_address }
output "media_bucket" { value = aws_s3_bucket.media.bucket }
