data "aws_availability_zones" "available" { state = "available" }
data "aws_ami" "amazon_linux" {
  most_recent = true
  owners      = ["amazon"]
  filter {
    name = "name"
    values = ["al2023-ami-*-x86_64"]
  }
  filter {
    name = "virtualization-type"
    values = ["hvm"]
  }
}

resource "aws_vpc" "main" {
  cidr_block           = var.vpc_cidr
  enable_dns_hostnames = true
  enable_dns_support   = true
}
resource "aws_subnet" "public" {
  count                   = 2
  vpc_id                  = aws_vpc.main.id
  cidr_block              = cidrsubnet(var.vpc_cidr, 4, count.index)
  availability_zone       = data.aws_availability_zones.available.names[count.index]
  map_public_ip_on_launch = true
}
resource "aws_subnet" "private" {
  count             = 2
  vpc_id            = aws_vpc.main.id
  cidr_block        = cidrsubnet(var.vpc_cidr, 4, count.index + 8)
  availability_zone = data.aws_availability_zones.available.names[count.index]
}
resource "aws_internet_gateway" "main" { vpc_id = aws_vpc.main.id }

resource "aws_security_group" "gateway" {
  name   = "prestige-gateway-public-https"
  vpc_id = aws_vpc.main.id
  ingress {
    from_port = 443
    to_port = 443
    protocol = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  ingress {
    from_port = 8080
    to_port = 8080
    protocol = "tcp"
    self = true
  }
  egress {
    from_port = 0
    to_port = 0
    protocol = "-1"
    cidr_blocks = [var.vpc_cidr]
  }
}
resource "aws_security_group" "private_services" {
  name   = "prestige-private-services"
  vpc_id = aws_vpc.main.id
  ingress {
    from_port = 8080
    to_port = 8080
    protocol = "tcp"
    security_groups = [aws_security_group.gateway.id]
  }
  ingress {
    from_port = 5432
    to_port = 5432
    protocol = "tcp"
    self = true
  }
  ingress {
    from_port = 9092
    to_port = 9092
    protocol = "tcp"
    self = true
  }
  egress {
    from_port = 0
    to_port = 0
    protocol = "-1"
    cidr_blocks = [var.vpc_cidr]
  }
}

resource "aws_lb" "gateway" {
  name               = "prestige-gateway"
  internal           = false
  load_balancer_type = "application"
  security_groups    = [aws_security_group.gateway.id]
  subnets            = aws_subnet.public[*].id
}
resource "aws_lb_target_group" "gateway" {
  name     = "prestige-gateway-v1"
  port     = 8080
  protocol = "HTTP"
  vpc_id   = aws_vpc.main.id
  health_check { path = "/actuator/health/readiness", matcher = "200-399" }
}
resource "aws_lb_listener" "https" {
  load_balancer_arn = aws_lb.gateway.arn
  port              = 443
  protocol          = "HTTPS"
  certificate_arn   = var.certificate_arn
  default_action { type = "forward", target_group_arn = aws_lb_target_group.gateway.arn }
}
resource "aws_launch_template" "gateway" {
  name_prefix   = "prestige-gateway-"
  image_id      = data.aws_ami.amazon_linux.id
  instance_type = var.gateway_instance_type
  vpc_security_group_ids = [aws_security_group.gateway.id]
  user_data = base64encode("#!/bin/bash\n# Pull immutable ${var.gateway_image} from the private registry; no secrets in AMI/user data.\n")
}
resource "aws_autoscaling_group" "gateway" {
  name                = "prestige-gateway-ha"
  min_size            = 2
  desired_capacity    = 2
  max_size            = 6
  vpc_zone_identifier = aws_subnet.public[*].id
  target_group_arns   = [aws_lb_target_group.gateway.arn]
  health_check_type   = "ELB"
  launch_template {
    id = aws_launch_template.gateway.id
    version = "$Latest"
  }
}

resource "aws_db_subnet_group" "private" {
  name = "prestige-private-db"
  subnet_ids = aws_subnet.private[*].id
}
resource "aws_db_instance" "core_primary" {
  identifier                  = "prestige-core-primary"
  engine                      = "postgres"
  engine_version              = "16"
  instance_class              = "db.t4g.medium"
  allocated_storage           = 100
  storage_encrypted           = true
  multi_az                    = true
  db_name                     = "coredb"
  username                    = "core_admin"
  manage_master_user_password = true
  backup_retention_period     = 35
  backup_window               = "18:00-18:30"
  maintenance_window          = "sun:19:00-sun:19:30"
  enabled_cloudwatch_logs_exports = ["postgresql", "upgrade"]
  deletion_protection         = true
  db_subnet_group_name        = aws_db_subnet_group.private.name
  vpc_security_group_ids      = [aws_security_group.private_services.id]
  skip_final_snapshot         = false
  final_snapshot_identifier   = "prestige-core-final"
}
resource "aws_db_instance" "core_read_replica" {
  identifier             = "prestige-core-read-replica"
  replicate_source_db   = aws_db_instance.core_primary.identifier
  instance_class        = "db.t4g.medium"
  storage_encrypted     = true
  multi_az              = true
  publicly_accessible   = false
  deletion_protection   = true
  db_subnet_group_name  = aws_db_subnet_group.private.name
  vpc_security_group_ids = [aws_security_group.private_services.id]
}
resource "aws_db_instance" "payment_primary" {
  identifier                  = "prestige-payment-primary"
  engine                      = "postgres"
  engine_version              = "16"
  instance_class              = "db.t4g.medium"
  allocated_storage           = 100
  storage_encrypted           = true
  multi_az                    = true
  db_name                     = "paymentdb"
  username                    = "payment_admin"
  manage_master_user_password = true
  backup_retention_period     = 35
  backup_window               = "18:30-19:00"
  maintenance_window          = "sun:19:30-sun:20:00"
  enabled_cloudwatch_logs_exports = ["postgresql", "upgrade"]
  deletion_protection         = true
  db_subnet_group_name        = aws_db_subnet_group.private.name
  vpc_security_group_ids      = [aws_security_group.private_services.id]
  skip_final_snapshot         = false
  final_snapshot_identifier   = "prestige-payment-final"
}
resource "aws_db_instance" "payment_read_replica" {
  identifier              = "prestige-payment-read-replica"
  replicate_source_db    = aws_db_instance.payment_primary.identifier
  instance_class         = "db.t4g.medium"
  storage_encrypted      = true
  multi_az               = true
  publicly_accessible    = false
  deletion_protection    = true
  db_subnet_group_name   = aws_db_subnet_group.private.name
  vpc_security_group_ids = [aws_security_group.private_services.id]
}

resource "aws_msk_cluster" "events" {
  cluster_name           = "prestige-events"
  kafka_version          = "3.7.x"
  number_of_broker_nodes = 3
  broker_node_group_info {
    instance_type   = "kafka.t3.small"
    client_subnets  = aws_subnet.private[*].id
    security_groups = [aws_security_group.private_services.id]
    storage_info { ebs_storage_info { volume_size = 100 } }
  }
  encryption_info {
    encryption_in_transit {
      client_broker = "TLS"
      in_cluster = true
    }
  }
  enhanced_monitoring = "PER_BROKER"
}
resource "aws_elasticache_subnet_group" "redis" {
  name = "prestige-redis"
  subnet_ids = aws_subnet.private[*].id
}
resource "aws_elasticache_replication_group" "redis" {
  replication_group_id       = "prestige-redis-ha"
  description                = "Prestige Planner Redis HA"
  engine                     = "redis"
  node_type                  = "cache.t4g.small"
  num_cache_clusters         = 2
  automatic_failover_enabled = true
  multi_az_enabled           = true
  at_rest_encryption_enabled = true
  transit_encryption_enabled = true
  subnet_group_name          = aws_elasticache_subnet_group.redis.name
  security_group_ids         = [aws_security_group.private_services.id]
}
resource "aws_s3_bucket" "media" { bucket_prefix = "prestige-planner-media-" }
resource "aws_s3_bucket_public_access_block" "media" {
  bucket = aws_s3_bucket.media.id
  block_public_acls = true
  block_public_policy = true
  ignore_public_acls = true
  restrict_public_buckets = true
}
resource "aws_s3_bucket_versioning" "media" {
  bucket = aws_s3_bucket.media.id
  versioning_configuration { status = "Enabled" }
}
resource "aws_s3_bucket_server_side_encryption_configuration" "media" {
  bucket = aws_s3_bucket.media.id
  rule { apply_server_side_encryption_by_default { sse_algorithm = "AES256" } }
}

resource "aws_secretsmanager_secret" "core_app" { name = "prestige/production/core/app" }
resource "aws_secretsmanager_secret" "payment_app" { name = "prestige/production/payment/app" }
resource "aws_secretsmanager_secret" "kafka_tls" { name = "prestige/production/kafka/tls" }
