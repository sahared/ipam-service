# ipam-service

Fabric IPAM — a portfolio REST service that allocates non-overlapping IPv4 subnets from hierarchical pools.

Design is **inspired by** public AWS VPC IPAM semantics (nested pools, allocate-by-CIDR, strong consistency) — not a claim about AWS internal fabric IPAM.

**Stack (locked):** Java 21 · Spring Boot · Spring JDBC + Flyway · PostgreSQL `cidr` + GiST `EXCLUDE` · API key auth · per-pool cooldown default `0` · AWS CDK stretch only.

## What’s in this repo

| Layer | Status |
| --- | --- |
| IPv4 CIDR math (`com.sahared.ipam.cidr`) | Week 1 — shipped |
| Spring Boot app + Flyway schema + pool hierarchy + allocate-by-CIDR | Week 2 — this PR |
| Allocate-by-size / gap walking, release, idempotency, locking strategies | Later |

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

Mutating endpoints (`POST`) require header `X-API-Key`. `GET` is open for local demo convenience.

## Schema highlights

Flyway migrations under `src/main/resources/db/migration/`:

1. `btree_gist` extension
2. `pool` — hierarchy (`parent_id`), `cidr`, `name`, `version`, `cooldown_seconds` (default 0), plus sibling GiST exclusion when `parent_id IS NOT NULL`
3. `allocation` — `EXCLUDE USING gist (pool_id WITH =, cidr inet_ops WITH &&) WHERE (status <> 'RELEASED')`

`inet_ops` is required so `&&` works on `cidr` in GiST.

## Run the app

Start Postgres 16 with a database/user matching the env vars above, then:

```bash
mvn spring-boot:run
```

### Example API calls

```bash
# Create root pool
curl -sS -X POST http://localhost:8080/v1/pools \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"fabric-root","cidr":"10.0.0.0/8"}'

# Create child pool (parentId from previous response)
curl -sS -X POST http://localhost:8080/v1/pools \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"pod-a","cidr":"10.0.1.0/24","parentId":"<pool-uuid>"}'

# Allocate a specific CIDR
curl -sS -X POST http://localhost:8080/v1/pools/<pool-uuid>/allocations \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"cidr":"10.0.1.0/26","owner":"team-net","reason":"leaf","ticket":"NET-1"}'

# Who owns an IP?
curl -sS "http://localhost:8080/v1/allocations?ip=10.0.1.10"

# Pool details
curl -sS "http://localhost:8080/v1/pools/<pool-uuid>"
```

Conflict / validation:

- **409** — overlapping allocation (or sibling pool)
- **422** — CIDR outside parent pool / requested pool
- **401** — missing/invalid API key on writes

## Tests

```bash
mvn test
```

- Unit + jqwik property tests for the CIDR library (`com.sahared.ipam.cidr`)
- Testcontainers PostgreSQL integration tests:
  - GiST exclusion rejects overlapping inserts (`AllocationExclusionConstraintTest`)
  - Happy-path allocate-by-CIDR, 409/422, pool hierarchy, who-owns (`AllocateByCidrIntegrationTest`)

Docker must be available for the integration tests.

## IPv4 CIDR module

Package: [`com.sahared.ipam.cidr`](src/main/java/com/sahared/ipam/cidr)

| Type | Role |
| --- | --- |
| `Ipv4Address` | Dotted-quad parse/format; unsigned compare / add / subtract |
| `Ipv4Cidr` | Network CIDR math used later by gap-walking and buddy allocators |
| `InvalidCidrException` | Invalid syntax, prefix, or host bits set |

```java
Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/24");
Ipv4Cidr first = parent.firstAlignedChild(26).orElseThrow(); // 10.0.0.0/26
boolean fits = parent.contains(Ipv4Address.parse("10.0.0.50"));
```

## Roadmap (later weeks)

Allocate-by-size / gap walking, release + cooldown, idempotency keys, three locking strategies, utilization metrics, buddy allocator, optional AWS CDK.
