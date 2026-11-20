# AWS deploy (CDK) — ECS Fargate + RDS

Portfolio stretch deploy for `ipam-service`: VPC, private RDS PostgreSQL 16, ECS Fargate behind an Application Load Balancer (HTTP), credentials in Secrets Manager.

This path is **optional**. Local `docker compose` remains the primary demo.

## What you get

| Resource | Notes |
| --- | --- |
| VPC | 2 AZs; public + isolated private subnets; **no NAT gateway** (cost) |
| RDS PostgreSQL 16 | `db.t4g.micro`, single-AZ, private; credentials in Secrets Manager |
| ECS Fargate | 0.25 vCPU / 512 MiB; public subnet + public IP (pulls image without NAT) |
| ALB | HTTP :80 → container :8080; health check `GET /actuator/health` |
| Secrets | RDS username/password + generated `IPAM_API_KEY` injected into the task |

Image build uses the repo-root `Dockerfile` via **CDK Docker asset** (builds and pushes to ECR on deploy). No separate ECR push step is required for the happy path.

## Cost caution

This is a **real** AWS account spend. Expect on the order of tens of USD/month while running (ALB + RDS + Fargate + small EBS), even with no NAT. Tear down when idle:

```bash
cd infra && npx cdk destroy
```

Prefer a short-lived sandbox account. Single-AZ RDS and no NAT keep the bill down for demos; they are **not** production HA.

## Prerequisites

- AWS account + IAM principal that can create VPC/ECS/RDS/ALB/Secrets/IAM/ECR
- [AWS CLI](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html) configured (`aws configure` or env credentials)
- Node.js 20+
- Docker (CDK builds the service image on deploy)
- JDK/Maven **not** required for deploy (image builds inside Docker)

## One-time bootstrap

```bash
cd infra
npm ci
export CDK_DEFAULT_ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
export CDK_DEFAULT_REGION=us-east-1   # or your region
npx cdk bootstrap aws://$CDK_DEFAULT_ACCOUNT/$CDK_DEFAULT_REGION
```

## Deploy

```bash
cd infra
npm ci
npx cdk deploy
```

CDK prints outputs including:

- `ServiceUrl` / `LoadBalancerDns` — base URL
- `ApiKeySecretArn` — fetch the API key for write calls
- `DbSecretArn` — RDS credentials (usually unused directly)

First boot runs Flyway against RDS (including `btree_gist`). ALB health grace is 180s so migrations can finish.

## Hit the ALB

```bash
# From deploy outputs:
export IPAM_URL=http://<LoadBalancerDns>

# Health (open)
curl -sS "$IPAM_URL/actuator/health"

# API key from Secrets Manager
export IPAM_API_KEY=$(aws secretsmanager get-secret-value \
  --secret-id <ApiKeySecretArn> \
  --query SecretString --output text)

# Create a root pool
curl -sS -X POST "$IPAM_URL/v1/pools" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"fabric-root","cidr":"10.0.0.0/8"}'
```

Same env vars as local: `IPAM_DB_*`, `IPAM_API_KEY`, `IPAM_LOCKING_STRATEGY`, `IPAM_ALLOCATOR_STRATEGY` (defaults: advisory + first-fit).

## Teardown

```bash
cd infra
npx cdk destroy
```

Removal policies are set to destroy demo data (RDS + secrets). Confirm the prompt (or use `--force`).

## Synth without an AWS account

Validates the template locally (no deploy, no credentials):

```bash
cd infra
./scripts/synth.sh
# or: npm ci && npx cdk synth
```

CI may run the same (`cdk-synth` workflow). It does **not** call `cdk deploy`.

## Manual ECR push (optional alternative)

If you prefer not to use the CDK asset build:

1. Create an ECR repository.
2. `docker build -t ipam-service:local .` from the repo root.
3. Tag/push to ECR.
4. Change `ecs.ContainerImage.fromAsset(...)` in `infra/lib/ipam-stack.ts` to `ecs.ContainerImage.fromEcrRepository(...)` (or `fromRegistry`).

## Follow-ups (not in this stack)

- **HTTPS** — ACM certificate + HTTPS listener (and redirect HTTP→HTTPS)
- Custom domain / Route 53
- Multi-AZ RDS, NAT + private Fargate tasks, larger task size
- Container Insights / alarms on 80% pool utilization metrics

## Layout

```text
infra/
  bin/ipam-infra.ts      # CDK app entry
  lib/ipam-stack.ts      # VPC + RDS + ECS/ALB
  scripts/synth.sh       # credential-free synth
  cdk.json
  package.json
```
