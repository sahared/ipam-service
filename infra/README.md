# IPAM AWS CDK app

TypeScript CDK stack for ECS Fargate + RDS PostgreSQL. Full runbook: [`../docs/aws-deploy.md`](../docs/aws-deploy.md).

```bash
npm ci
npx cdk synth    # no AWS account required
npx cdk deploy   # requires credentials + Docker + bootstrap
npx cdk destroy
```
