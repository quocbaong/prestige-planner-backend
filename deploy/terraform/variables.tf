variable "aws_region" { type = string, default = "ap-southeast-1" }
variable "vpc_cidr" { type = string, default = "10.42.0.0/16" }
variable "certificate_arn" { type = string, description = "ACM certificate for the public HTTPS listener" }
variable "gateway_image" { type = string, description = "Immutable registry image URI for gateway" }
variable "gateway_instance_type" { type = string, default = "t3.small" }
