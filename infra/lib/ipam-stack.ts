import * as path from 'node:path';
import * as cdk from 'aws-cdk-lib';
import * as ec2 from 'aws-cdk-lib/aws-ec2';
import * as ecs from 'aws-cdk-lib/aws-ecs';
import * as ecsPatterns from 'aws-cdk-lib/aws-ecs-patterns';
import * as logs from 'aws-cdk-lib/aws-logs';
import * as rds from 'aws-cdk-lib/aws-rds';
import * as secretsmanager from 'aws-cdk-lib/aws-secretsmanager';
import { Construct } from 'constructs';

/**
 * Deployable portfolio stack:
 * - VPC (public + isolated private; no NAT — Fargate tasks use public IPs)
 * - RDS PostgreSQL 16 (private, Secrets Manager credentials)
 * - ECS Fargate service + ALB (HTTP; HTTPS/ACM noted as follow-up)
 * - DB + API key secrets injected into the task
 */
export class IpamStack extends cdk.Stack {
  constructor(scope: Construct, id: string, props?: cdk.StackProps) {
    super(scope, id, props);

    const vpc = new ec2.Vpc(this, 'Vpc', {
      maxAzs: 2,
      natGateways: 0,
      subnetConfiguration: [
        {
          name: 'Public',
          subnetType: ec2.SubnetType.PUBLIC,
          cidrMask: 24,
        },
        {
          name: 'Isolated',
          subnetType: ec2.SubnetType.PRIVATE_ISOLATED,
          cidrMask: 24,
        },
      ],
    });

    const apiKeySecret = new secretsmanager.Secret(this, 'ApiKey', {
      description: 'IPAM X-API-Key value for mutating REST calls',
      generateSecretString: {
        passwordLength: 32,
        excludePunctuation: true,
      },
      removalPolicy: cdk.RemovalPolicy.DESTROY,
    });

    const dbSecurityGroup = new ec2.SecurityGroup(this, 'DbSecurityGroup', {
      vpc,
      description: 'RDS PostgreSQL - allow from ECS tasks only',
      allowAllOutbound: false,
    });

    const database = new rds.DatabaseInstance(this, 'Postgres', {
      engine: rds.DatabaseInstanceEngine.postgres({
        version: rds.PostgresEngineVersion.VER_16,
      }),
      vpc,
      vpcSubnets: { subnetType: ec2.SubnetType.PRIVATE_ISOLATED },
      securityGroups: [dbSecurityGroup],
      credentials: rds.Credentials.fromGeneratedSecret('ipam', {
        secretName: 'ipam/rds/credentials',
      }),
      databaseName: 'ipam',
      instanceType: ec2.InstanceType.of(
        ec2.InstanceClass.T4G,
        ec2.InstanceSize.MICRO,
      ),
      allocatedStorage: 20,
      maxAllocatedStorage: 50,
      storageType: rds.StorageType.GP3,
      storageEncrypted: true,
      multiAz: false,
      publiclyAccessible: false,
      deletionProtection: false,
      removalPolicy: cdk.RemovalPolicy.DESTROY,
      backupRetention: cdk.Duration.days(1),
      deleteAutomatedBackups: true,
      cloudwatchLogsExports: ['postgresql'],
    });

    const cluster = new ecs.Cluster(this, 'Cluster', {
      vpc,
      containerInsightsV2: ecs.ContainerInsights.DISABLED,
    });

    const repoRoot = path.join(__dirname, '..', '..');

    const service = new ecsPatterns.ApplicationLoadBalancedFargateService(
      this,
      'Service',
      {
        cluster,
        cpu: 256,
        memoryLimitMiB: 512,
        desiredCount: 1,
        publicLoadBalancer: true,
        assignPublicIp: true,
        taskSubnets: { subnetType: ec2.SubnetType.PUBLIC },
        circuitBreaker: { rollback: true },
        minHealthyPercent: 100,
        maxHealthyPercent: 200,
        listenerPort: 80,
        healthCheckGracePeriod: cdk.Duration.seconds(180),
        taskImageOptions: {
          image: ecs.ContainerImage.fromAsset(repoRoot, {
            file: 'Dockerfile',
            exclude: [
              'infra/node_modules',
              'infra/cdk.out',
              'infra/dist',
              '**/target',
              '.git',
              'docs',
              'docker',
              '.github',
            ],
          }),
          containerName: 'ipam',
          containerPort: 8080,
          enableLogging: true,
          logDriver: ecs.LogDrivers.awsLogs({
            streamPrefix: 'ipam',
            logRetention: logs.RetentionDays.ONE_WEEK,
          }),
          environment: {
            IPAM_DB_URL: `jdbc:postgresql://${database.dbInstanceEndpointAddress}:5432/ipam`,
            IPAM_PORT: '8080',
            IPAM_LOCKING_STRATEGY: 'advisory',
            IPAM_ALLOCATOR_STRATEGY: 'first-fit',
          },
          secrets: {
            IPAM_DB_USER: ecs.Secret.fromSecretsManager(
              database.secret!,
              'username',
            ),
            IPAM_DB_PASSWORD: ecs.Secret.fromSecretsManager(
              database.secret!,
              'password',
            ),
            IPAM_API_KEY: ecs.Secret.fromSecretsManager(apiKeySecret),
          },
        },
      },
    );

    service.targetGroup.configureHealthCheck({
      path: '/actuator/health',
      healthyHttpCodes: '200',
      interval: cdk.Duration.seconds(30),
      timeout: cdk.Duration.seconds(5),
      healthyThresholdCount: 2,
      unhealthyThresholdCount: 5,
    });

    // ALB → service is already allowed by the pattern; service → RDS:
    database.connections.allowDefaultPortFrom(
      service.service,
      'ECS tasks to PostgreSQL',
    );

    new cdk.CfnOutput(this, 'LoadBalancerDns', {
      value: service.loadBalancer.loadBalancerDnsName,
      description: 'ALB DNS name — hit http://<dns>/actuator/health',
    });

    new cdk.CfnOutput(this, 'ServiceUrl', {
      value: `http://${service.loadBalancer.loadBalancerDnsName}`,
      description: 'Base URL for the IPAM REST API (HTTP demo)',
    });

    new cdk.CfnOutput(this, 'ApiKeySecretArn', {
      value: apiKeySecret.secretArn,
      description:
        'Secrets Manager ARN for IPAM_API_KEY (use as X-API-Key on writes)',
    });

    new cdk.CfnOutput(this, 'DbSecretArn', {
      value: database.secret!.secretArn,
      description: 'RDS credentials secret (username / password)',
    });

    new cdk.CfnOutput(this, 'HttpsFollowUp', {
      value:
        'HTTP only for this portfolio demo. Add an ACM certificate + HTTPS listener for production.',
      description: 'Security follow-up',
    });
  }
}
