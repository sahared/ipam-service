#!/usr/bin/env node
import 'source-map-support/register';
import * as cdk from 'aws-cdk-lib';
import { IpamStack } from '../lib/ipam-stack';

const app = new cdk.App();

/**
 * Portfolio demo stack: ECS Fargate + ALB + RDS PostgreSQL.
 *
 * Deploy with credentials configured (`aws configure` / env vars). Synth does
 * not require an AWS account — omit CDK_DEFAULT_* for an env-agnostic template.
 */
const env =
  process.env.CDK_DEFAULT_ACCOUNT || process.env.CDK_DEFAULT_REGION
    ? {
        account: process.env.CDK_DEFAULT_ACCOUNT,
        region: process.env.CDK_DEFAULT_REGION ?? 'us-east-1',
      }
    : undefined;

new IpamStack(app, 'IpamServiceStack', {
  env,
  description:
    'Fabric IPAM REST service — ECS Fargate, Application Load Balancer, RDS PostgreSQL 16',
  tags: {
    Project: 'ipam-service',
    ManagedBy: 'cdk',
  },
});

app.synth();
