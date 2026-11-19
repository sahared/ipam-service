# ipam-service

Fabric IPAM — a portfolio REST service that allocates non-overlapping IPv4 subnets from hierarchical pools.

Design is **inspired by** public AWS VPC IPAM semantics (nested pools, allocate by size or CIDR, strong consistency) — not a claim about AWS internal fabric IPAM.

**Stack (locked):** Java 21 · Spring Boot · Spring JDBC + Flyway · PostgreSQL `cidr` + GiST `EXCLUDE` · API key auth · per-pool cooldown default `0` · AWS CDK stretch only.

## What’s in this repo

| Layer | Status |
| --- | --- |
| IPv4 CIDR math (`com.sahared.ipam.cidr`) | Week 1 — shipped |
| Spring Boot + Flyway + pools + allocate-by-CIDR + GiST EXCLUDE | Week 2 — shipped |
| Allocate-by-size (first-fit), release + cooldown, idempotency, free-blocks | Week 3 — this PR |
| Three locking strategy benchmarks, buddy allocator, metrics/CDK | Later |

## Requirements

- JDK 21+
- Maven 3.8+
- PostgreSQL 16+ (app runtime)
- Docker (for Testcontainers integration tests)

## Configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `IPAM_DB_URL` | `jdbc:postgresql://localhost:5432/ipam` | JDBC URL |
| `IPAM_DB_USER` | `ipam` | DB user |
| `IPAM_DB_PASSWORD` | `ipam` | DB password |
| `IPAM_API_KEY` | `dev-api-key-change-me` | Required on mutating requests via `X-API-Key` |
| `IPAM_PORT` | `8080` | HTTP port |

Mutating endpoints (`POST`, `DELETE`) require header `X-API-Key`. `GET` is open for local demo convenience.

## Schema highlights

Flyway migrations under `src/main/resources/db/migration/`:

1. `btree_gist` extension
2. `pool` — hierarchy (`parent_id`), `cidr`, `name`, `version`, `cooldown_seconds` (default 0), sibling GiST exclusion
3. `allocation` — `EXCLUDE USING gist (pool_id WITH =, cidr inet_ops WITH &&) WHERE (status <> 'RELEASED')`
4. Release cooldown + idempotency — statuses `ACTIVE` / `COOLING` / `RELEASED`, `released_at` / `reusable_after`, unique `(pool_id, idempotency_key)`

`COOLING` rows still participate in the exclusion constraint until `reusable_after`, then flip to `RELEASED` on the next allocate (or free-blocks) for that pool.

## Run the app

Start Postgres 16 with a database/user matching the env vars above, then:

```bash
mvn spring-boot:run
```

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

# List free half-open ranges
curl -sS "http://localhost:8080/v1/pools/<pool-uuid>/free-blocks"

# Release (honors pool cooldown_seconds)
curl -sS -X DELETE http://localhost:8080/v1/allocations/<allocation-uuid> \
  -H "X-API-Key: $IPAM_API_KEY"

# Who owns an IP?
curl -sS "http://localhost:8080/v1/allocations?ip=10.0.1.10"
```

Provide **exactly one** of `cidr` or `prefixLength` on allocate. Retries with the same `Idempotency-Key` return the original allocation (`200` replay vs `201` create).

Conflict / validation:

- **409** — overlapping allocation (or sibling pool)
- **422** — CIDR outside pool / invalid prefix / pool exhausted
- **401** — missing/invalid API key on writes

## Tests

```bash
mvn test
```

- Unit + jqwik property tests for the CIDR library and first-fit gap walker
- Testcontainers PostgreSQL integration tests:
  - GiST exclusion rejects overlapping inserts
  - Allocate-by-CIDR and allocate-by-size
  - Release + per-pool cooldown
  - Idempotent retry
  - Free-blocks listing

Docker must be available for the integration tests.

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

Three locking strategy benchmarks, buddy allocator, utilization metrics, optional AWS CDK.
