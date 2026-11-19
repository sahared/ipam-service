# ipam-service

Fabric IPAM — a portfolio REST service that allocates non-overlapping IPv4 subnets from hierarchical pools.

Design is **inspired by** public AWS VPC IPAM semantics (nested pools, allocate by size or CIDR, strong consistency) — not a claim about AWS internal fabric IPAM.

**Stack (locked):** Java 21 · Spring Boot · Spring JDBC + Flyway · PostgreSQL `cidr` + GiST `EXCLUDE` · API key auth · per-pool cooldown default `0` · pluggable allocation locks (default **advisory**) · Micrometer + Prometheus · AWS CDK stretch only.

## What’s in this repo

| Layer | Status |
| --- | --- |
| IPv4 CIDR math (`com.sahared.ipam.cidr`) | Week 1 — shipped |
| Spring Boot + Flyway + pools + allocate-by-CIDR + GiST EXCLUDE | Week 2 — shipped |
| Allocate-by-size (first-fit), release + cooldown, idempotency, free-blocks | Week 3 — shipped |
| Pluggable locking strategies + concurrency stress + benchmark | Week 4 — shipped |
| Audit log, utilization / fragmentation, Micrometer + Prometheus, compose demo | Week 5 — this PR |
| Buddy allocator, optional CDK | Later |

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

Mutating endpoints (`POST`, `DELETE`) require header `X-API-Key`. `GET` is open for local demo convenience. Actuator (`/actuator/*`) is open for scrape.

### Locking strategies

GiST `EXCLUDE … inet_ops WITH &&` is always on. The pluggable strategy only controls how allocate work is serialized (or not) before insert:

| Strategy | Mechanism | Best for |
| --- | --- | --- |
| **advisory** (default) | `pg_advisory_xact_lock` hashed from pool UUID | Hot pools; NetBox-style; no pool-row contention |
| **pessimistic** | `SELECT … FROM pool WHERE id=? FOR UPDATE` | Simple demos |
| **optimistic** | No pre-lock; on `23P01` savepoint-rollback, recompute next first-fit, retry | Many cold pools / low contention |

Measured numbers: see [`docs/locking-benchmark.md`](docs/locking-benchmark.md).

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

Flyway migrations under `src/main/resources/db/migration/`:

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
mvn spring-boot:run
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

# Allocate by size (first-fit gap walking, aligned)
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
- **422** — CIDR outside pool / invalid prefix / pool exhausted
- **401** — missing/invalid API key on writes

## Tests

```bash
mvn test
```

- Unit + jqwik property tests for the CIDR library and first-fit gap walker
- Unit tests for utilization / fragmentation math
- Testcontainers PostgreSQL integration tests:
  - GiST exclusion rejects overlapping inserts
  - Allocate-by-CIDR and allocate-by-size
  - Release + per-pool cooldown
  - Idempotent retry
  - Free-blocks listing
  - Audit writes + utilization enrichment + Prometheus scrape / 80% alert counter
  - **Concurrency stress** — advisory/pessimistic: 50×200 allocate-by-size; optimistic: narrower fan-in — asserts unique CIDRs and SQL overlap count = 0
  - **Benchmark harness** (`LockingBenchmarkTest`) — see [`docs/locking-benchmark.md`](docs/locking-benchmark.md)

Stress / benchmark only:

```bash
mvn -Dtest='*ConcurrencyStressTest' test
mvn -Dtest=LockingBenchmarkTest test
```

Docker must be available for the integration tests. Surefire sets `DOCKER_API_VERSION=1.44` for Docker Engine 29+ compatibility.

## IPv4 CIDR module

Package: [`com.sahared.ipam.cidr`](src/main/java/com/sahared/ipam/cidr)

| Type | Role |
| --- | --- |
| `Ipv4Address` | Dotted-quad parse/format; unsigned compare / add / subtract |
| `Ipv4Cidr` | Network CIDR math (alignment, containment, gap primitives) |
| `FirstFitGapWalker` | First-fit allocate-by-size over occupied blocks |
| `InvalidCidrException` | Invalid syntax, prefix, or host bits set |

```java
Ipv4Cidr pool = Ipv4Cidr.parse("10.0.0.0/24");
Optional<Ipv4Cidr> next = FirstFitGapWalker.findFirstFit(
        pool, List.of(Ipv4Cidr.parse("10.0.0.0/26")), 26);
// → 10.0.0.64/26
```

## Roadmap (later weeks)

Buddy allocator, optional AWS CDK (ECS + RDS).
