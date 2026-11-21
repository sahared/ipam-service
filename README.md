# ipam-service

[![ci](https://github.com/sahared/ipam-service/actions/workflows/ci.yml/badge.svg)](https://github.com/sahared/ipam-service/actions/workflows/ci.yml)
[![cdk-synth](https://github.com/sahared/ipam-service/actions/workflows/cdk-synth.yml/badge.svg)](https://github.com/sahared/ipam-service/actions/workflows/cdk-synth.yml)

Fabric IPAM — a portfolio REST service that allocates non-overlapping IPv4 and IPv6 subnets from hierarchical pools.

Design is **inspired by** public AWS VPC IPAM semantics (nested pools, allocate by size or CIDR, strong consistency) — not a claim about AWS internal fabric IPAM.

| Doc | Purpose |
| --- | --- |
| [`docs/design.md`](docs/design.md) | Amazon-style design narrative (problem, API, GiST exclusion, locking/allocator benchmarks, CAP, interview FAQ) |
| [`docs/demo-walkthrough.md`](docs/demo-walkthrough.md) | ~15–20 min interview demo (compose, CLI, allocate/release, metrics) |
| [`docs/resume-bullets.md`](docs/resume-bullets.md) | Resume bullets with **measured** throughput / fragmentation / stress numbers |
| [`docs/locking-benchmark.md`](docs/locking-benchmark.md) · [`docs/allocator-benchmark.md`](docs/allocator-benchmark.md) | Benchmark sources of truth |
| [`load/`](load/) | k6 allocate-by-size load script against a running base URL |
| [`docs/aws-deploy.md`](docs/aws-deploy.md) | Optional CDK (ECS Fargate + RDS) runbook |

**Stack (locked):** Java 21 · Spring Boot · Spring JDBC + Flyway · PostgreSQL `cidr` + GiST `EXCLUDE` · API key auth · per-pool cooldown default `0` · pluggable locks (default **advisory**) · pluggable allocate-by-size (default **first-fit**, optional **buddy**) · Micrometer + Prometheus · AWS CDK stretch only.

## What’s in this repo

| Layer | Status |
| --- | --- |
| IPv4 CIDR math (`com.sahared.ipam.cidr`) | Week 1 — shipped |
| Spring Boot + Flyway + pools + allocate-by-CIDR + GiST EXCLUDE | Week 2 — shipped |
| Allocate-by-size (first-fit), release + cooldown, idempotency, free-blocks | Week 3 — shipped |
| Pluggable locking strategies + concurrency stress + benchmark | Week 4 — shipped |
| Audit log, utilization / fragmentation, Micrometer + Prometheus, compose demo | Week 5 — shipped |
| Buddy allocator + pluggable allocation strategy + fragmentation benchmark | Stretch — shipped |
| IPv6 CIDR math + end-to-end pools/allocations (single-family pools) | Shipped |
| Picocli CLI client (`cli` module) | Shipped |
| AWS CDK (ECS Fargate + RDS + ALB) | Stretch — shipped ([`docs/aws-deploy.md`](docs/aws-deploy.md)) |

## Modules

| Module | Artifact | Role |
| --- | --- | --- |
| `service/` | `ipam-service` | Spring Boot REST API |
| `cli/` | `ipam-cli` | Picocli CLI that calls the REST API (no local allocation logic) |
| `infra/` | CDK (TypeScript) | Optional ECS Fargate + RDS + ALB deploy |

## Requirements

- JDK 21+
- Maven 3.8+
- PostgreSQL 16+ (app runtime)
- Docker (for Testcontainers integration tests; also for compose demo)

## Configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `IPAM_DB_URL` | `jdbc:postgresql://localhost:5432/ipam` | JDBC URL |
| `IPAM_DB_USER` | `ipam` | DB user |
| `IPAM_DB_PASSWORD` | `ipam` | DB password |
| `IPAM_API_KEY` | `dev-api-key-change-me` | Required on mutating requests via `X-API-Key` |
| `IPAM_PORT` | `8080` | HTTP port |
| `IPAM_LOCKING_STRATEGY` | `advisory` | `advisory` \| `pessimistic` \| `optimistic` |
| `IPAM_LOCKING_OPTIMISTIC_MAX_RETRIES` | `64` | Cap on GiST-conflict retries (optimistic only) |
| `IPAM_ALLOCATOR_STRATEGY` | `first-fit` | `first-fit` \| `buddy` |
| `IPAM_BASE_URL` | `http://localhost:8080` | CLI default base URL (`--base-url`) |

Mutating endpoints (`POST`, `DELETE`) require header `X-API-Key`. `GET` is open for local demo convenience. Actuator (`/actuator/*`) is open for scrape.

### Locking strategies

GiST `EXCLUDE … inet_ops WITH &&` is always on. The pluggable strategy only controls how allocate work is serialized (or not) before insert:

| Strategy | Mechanism | Best for |
| --- | --- | --- |
| **advisory** (default) | `pg_advisory_xact_lock` hashed from pool UUID | Hot pools; NetBox-style; no pool-row contention |
| **pessimistic** | `SELECT … FROM pool WHERE id=? FOR UPDATE` | Simple demos |
| **optimistic** | No pre-lock; on `23P01` savepoint-rollback, recompute next size candidate, retry | Many cold pools / low contention |

Measured numbers: see [`docs/locking-benchmark.md`](docs/locking-benchmark.md).

### Allocation strategies

GiST `EXCLUDE` is always on. `ipam.allocator.strategy` only changes how
allocate-by-size picks the next CIDR:

| Strategy | Mechanism | Best for |
| --- | --- | --- |
| **first-fit** (default) | Gap walk; first aligned candidate | Predictable “next free”; production default |
| **buddy** | Power-of-two splits from free buddy blocks; coalesce free buddies when space is `RELEASED` (not `COOLING`) | Mixed sizes + churn; lower fragmentation in measured runs |

```bash
IPAM_ALLOCATOR_STRATEGY=first-fit   # default
IPAM_ALLOCATOR_STRATEGY=buddy
```

Measured fragmentation vs first-fit: [`docs/allocator-benchmark.md`](docs/allocator-benchmark.md).

### Observability

| Endpoint | Purpose |
| --- | --- |
| `GET /actuator/prometheus` | Prometheus scrape (Micrometer) |
| `GET /actuator/health` | Liveness |
| `GET /v1/pools/{id}` | Pool + nested `utilization` |
| `GET /v1/pools/{id}/utilization` | Utilization / fragmentation only |
| `GET /v1/pools/{id}/audit` | Audit trail for the pool |
| `GET /v1/allocations/{id}/audit` | Audit trail for one allocation |

When pool utilization crosses **80%**, the service increments `ipam_pool_utilization_high_total` and logs `IPAM_UTILIZATION_ALERT`. Alert rule examples and the Grafana dashboard live in [`docs/observability.md`](docs/observability.md).

## Schema highlights

Flyway migrations under `service/src/main/resources/db/migration/`:

1. `btree_gist` extension
2. `pool` — hierarchy (`parent_id`), `cidr`, `name`, `version`, `cooldown_seconds` (default 0), sibling GiST exclusion
3. `allocation` — `EXCLUDE USING gist (pool_id WITH =, cidr inet_ops WITH &&) WHERE (status <> 'RELEASED')`
4. Release cooldown + idempotency — statuses `ACTIVE` / `COOLING` / `RELEASED`, `released_at` / `reusable_after`, unique `(pool_id, idempotency_key)`
5. `audit_event` — append-only `POOL_CREATED` / `ALLOCATION_CREATED` / `ALLOCATION_RELEASED` with actor, reason, ticket, detail

`COOLING` rows still participate in the exclusion constraint until `reusable_after`, then flip to `RELEASED` on the next allocate (or free-blocks / utilization) for that pool.

## Run the app

### Local Maven + Postgres

Start Postgres 16 with a database/user matching the env vars above, then:

```bash
mvn -pl service spring-boot:run
```

### Full observability stack

```bash
docker compose up --build
```

| Service | URL |
| --- | --- |
| IPAM | http://localhost:8080 |
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (admin / admin) — **IPAM Overview** dashboard |

### Example API calls

```bash
# Create root pool (optional per-pool cooldown; default 0 = immediate reuse)
curl -sS -X POST http://localhost:8080/v1/pools \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"fabric-root","cidr":"10.0.0.0/8","cooldownSeconds":0}'

# Allocate by exact CIDR
curl -sS -X POST http://localhost:8080/v1/pools/<pool-uuid>/allocations \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: leaf-1" \
  -d '{"cidr":"10.0.1.0/26","owner":"team-net","reason":"leaf","ticket":"NET-1"}'

# Allocate by size (strategy from IPAM_ALLOCATOR_STRATEGY; default first-fit)
curl -sS -X POST http://localhost:8080/v1/pools/<pool-uuid>/allocations \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: leaf-2" \
  -d '{"prefixLength":26,"owner":"team-net","reason":"next free /26"}'

# Utilization + fragmentation
curl -sS "http://localhost:8080/v1/pools/<pool-uuid>/utilization"

# Audit trail
curl -sS "http://localhost:8080/v1/pools/<pool-uuid>/audit"

# List free half-open ranges
curl -sS "http://localhost:8080/v1/pools/<pool-uuid>/free-blocks"

# Release (honors pool cooldown_seconds)
curl -sS -X DELETE http://localhost:8080/v1/allocations/<allocation-uuid> \
  -H "X-API-Key: $IPAM_API_KEY"

# Who owns an IP?
curl -sS "http://localhost:8080/v1/allocations?ip=10.0.1.10"

# Prometheus scrape
curl -sS "http://localhost:8080/actuator/prometheus" | head
```

Provide **exactly one** of `cidr` or `prefixLength` on allocate. Retries with the same `Idempotency-Key` return the original allocation (`200` replay vs `201` create).

Conflict / validation:

- **409** — overlapping allocation, sibling pool, or optimistic retry exhaustion
- **422** — CIDR outside pool / invalid prefix / pool exhausted / **address family mismatch**
- **401** — missing/invalid API key on writes

### IPv6

Same endpoints as IPv4. Pools are **single-family** (no dual-stack in one pool).
Utilization address counts use `BigInteger` so `/64` (`2^64`) does not overflow.
Allocators never materialize huge address sets — see [`docs/ipv6.md`](docs/ipv6.md).

```bash
# IPv6 root pool + rack /64
curl -sS -X POST http://localhost:8080/v1/pools \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"dc1-v6","cidr":"2001:db8:a::/48"}'

curl -sS -X POST http://localhost:8080/v1/pools/<pool-uuid>/allocations \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: rack-1" \
  -d '{"prefixLength":64,"owner":"rack-a"}'
```

## CLI client

The `cli` module is a thin HTTP client (Java 21 `HttpClient` + picocli). It does **not** reimplement allocation — every command hits the running REST API.

### Build

```bash
mvn -pl cli -am package -DskipTests
# shaded jar:
java -jar cli/target/ipam-cli-0.1.0-SNAPSHOT.jar --help
```

Global flags (also via env):

| Flag | Env | Default |
| --- | --- | --- |
| `--base-url` | `IPAM_BASE_URL` | `http://localhost:8080` |
| `--api-key` | `IPAM_API_KEY` | `dev-api-key-change-me` |
| `--format` / `-f` | — | `text` (`json` also supported) |

HTTP errors print the status and body to stderr and exit with code `1`.

### Example session

With the service running on `:8080`:

```bash
export IPAM_API_KEY=dev-api-key-change-me
alias ipam='java -jar cli/target/ipam-cli-0.1.0-SNAPSHOT.jar'

# Create root pool
ipam pool create --name fabric-root --cidr 10.0.0.0/8 --format json
# → note the pool id from the response

POOL=<pool-uuid>

# Allocate by size (Idempotency-Key supported)
ipam allocate --pool "$POOL" --prefix-length 26 --owner team-net \
  --reason "leaf" --ticket NET-1 --idempotency-key leaf-1

# Allocate exact CIDR
ipam allocate --pool "$POOL" --cidr 10.0.1.0/26 --owner team-net -k leaf-exact

# Free blocks, lookup, audit
ipam free-blocks "$POOL"
ipam lookup --ip 10.0.1.10
ipam audit pool "$POOL" --limit 20

# Release
ipam release <allocation-uuid>
```

Commands: `pool create|get`, `allocate`, `release`, `lookup`, `free-blocks`, `audit pool|allocation`.

## CI

GitHub Actions:

| Workflow | When | What |
| --- | --- | --- |
| [`ci.yml`](.github/workflows/ci.yml) | PRs + pushes to `main` | `mvn test` for the reactor (`service` + `cli`); Docker for Testcontainers; excludes `@Tag("benchmark")` for CI time |
| [`cdk-synth.yml`](.github/workflows/cdk-synth.yml) | Changes under `infra/` / Dockerfile | `npx cdk synth` (no AWS account) |

## Load (k6)

HTTP allocate load against a **running** instance — see [`load/README.md`](load/README.md):

```bash
# after creating a pool with free space:
k6 run -e IPAM_BASE_URL=http://localhost:8080 \
       -e IPAM_API_KEY=dev-api-key-change-me \
       -e IPAM_POOL_ID=<pool-uuid> \
       load/allocate.js
```

## Tests

```bash
mvn test                  # service (Testcontainers) + cli (WireMock); includes benchmarks
mvn test -DexcludedGroups=benchmark   # same as CI
mvn -pl cli test          # CLI only — no Docker required
mvn -pl service test      # REST service only
```

- Unit + jqwik property tests for the CIDR library (IPv4 + IPv6), first-fit gap walker, and buddy allocator
- CLI WireMock tests for create/allocate/release/lookup/free-blocks/audit + nonzero exit on HTTP errors
- Unit tests for utilization / fragmentation math (`BigInteger` for IPv6)
- Testcontainers PostgreSQL integration tests:
  - GiST exclusion rejects overlapping inserts
  - Allocate-by-CIDR and allocate-by-size (first-fit default)
  - Buddy allocate-by-size + release coalesce (`BuddyAllocatorIntegrationTest`)
  - **IPv6** rack-style `/64` allocate, free-blocks, who-owns, mixed-family 422 (`Ipv6AllocationIntegrationTest`)
  - Release + per-pool cooldown
  - Idempotent retry
  - Free-blocks listing
  - Audit writes + utilization enrichment + Prometheus scrape / 80% alert counter
  - **Concurrency stress** — advisory/pessimistic: 50×200 allocate-by-size; optimistic: narrower fan-in — asserts unique CIDRs and SQL overlap count = 0
  - **Benchmark harnesses** — locking ([`docs/locking-benchmark.md`](docs/locking-benchmark.md)) and allocator fragmentation ([`docs/allocator-benchmark.md`](docs/allocator-benchmark.md))

Stress / benchmark only:

```bash
mvn -pl service -Dtest='*ConcurrencyStressTest' test
mvn -pl service -Dtest=LockingBenchmarkTest test
mvn -pl service -Dtest=AllocatorFragmentationBenchmarkTest test
```

Docker must be available for the service integration tests. Surefire sets `DOCKER_API_VERSION=1.44` for Docker Engine 29+ compatibility. CLI tests use WireMock only.

## CIDR module

Package: [`com.sahared.ipam.cidr`](service/src/main/java/com/sahared/ipam/cidr)

| Type | Role |
| --- | --- |
| `Ipv4Address` / `Ipv6Address` | Host parse/format; unsigned compare / add / subtract |
| `Ipv4Cidr` / `Ipv6Cidr` | Network CIDR math (alignment, containment, buddy, gap primitives) |
| `Cidrs` / `IpFamily` | Family detection + shared parse helpers |
| `FirstFitGapWalker` | First-fit allocate-by-size (IPv4 + IPv6 overloads) |
| `BuddyAllocator` | Power-of-two buddy split / coalesce (IPv4 + IPv6) |
| `InvalidCidrException` | Invalid syntax, prefix, or host bits set |

```java
Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
Optional<Ipv4Cidr> next = FirstFitGapWalker.findFirstFit(
        pool, List.of(Ipv4Cidr.parse("10.0.0.0/26")), 26);
// → 10.0.0.64/26

Ipv6Cidr v6 = Ipv6Cidr.parse("2001:db8:a::/48");
Optional<Ipv6Cidr> rack = FirstFitGapWalker.findFirstFit(v6, List.of(), 64);
// → 2001:db8:a::/64
```

Pluggable service wiring: `com.sahared.ipam.allocator` (`AllocationAlgorithm`,
`first-fit` \| `buddy` via `IPAM_ALLOCATOR_STRATEGY`).

IPv6 usage notes: [`docs/ipv6.md`](docs/ipv6.md).

## AWS deploy (CDK stretch)

Optional ECS Fargate + RDS PostgreSQL stack under [`infra/`](infra/). Runbook: [`docs/aws-deploy.md`](docs/aws-deploy.md).

```bash
cd infra && npm ci && npx cdk synth    # no AWS account required
cd infra && npx cdk deploy             # credentials + Docker + bootstrap
cd infra && npx cdk destroy            # teardown — watch costs while running
```

Local `docker compose up --build` is unchanged.
