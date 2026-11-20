# Fabric IPAM REST Service — Design Document

| Field | Value |
| --- | --- |
| **Title** | Fabric IPAM: strongly consistent non-overlapping CIDR allocation |
| **Authors** | Sahared (portfolio) |
| **Status** | Implemented (Weeks 1–5 + buddy + IPv6 + CLI + CDK stretch) |
| **Audience** | NFE / Amazon interview prep; reviewers of the `ipam-service` portfolio |
| **Related** | Project store research brief · [`locking-benchmark.md`](locking-benchmark.md) · [`allocator-benchmark.md`](allocator-benchmark.md) · [`observability.md`](observability.md) · [`ipv6.md`](ipv6.md) |
| **Framing** | Design is **inspired by** public [AWS VPC IPAM](https://docs.aws.amazon.com/vpc/latest/ipam/how-it-works-ipam.html) semantics — **not** a claim about AWS internal data-center IPAM (AWS does not publish that). |

---

## 1. Problem

Network operators (cloud VPCs, fabric pods, lab racks) need to hand out **non-overlapping** IPv4 and IPv6 prefixes from hierarchical address space. Overlap is a correctness bug: routing blackholes, ACL holes, and silent double-use of the same subnet.

Open-source tools (NetBox historically, client-side “GET available → POST create” loops) have shown that **check-then-insert under concurrency assigns the same CIDR twice**. Cloud APIs (AWS `AllocateIpamPoolCidr`) document the opposite contract: allocate with **strong consistency** so the returned CIDR does not overlap other allocations from the same pool.

We built a small, testable REST service that makes that contract the product: PostgreSQL GiST exclusion as the hard guard, pluggable locking and allocators on top, idempotent retries, audit, and measured benchmarks — suitable as an NFE portfolio artifact and as interview Dive Deep material.

### Goals

1. **Never allocate overlapping live CIDRs** in the same pool (prove with SQL invariant under concurrency).
2. Support **hierarchical pools** and allocate by **size** or **explicit CIDR** (AWS-shaped API).
3. Make allocate **idempotent** under client retries (`Idempotency-Key` ≈ `ClientToken`).
4. Ship **measurable** locking and fragmentation trade-offs (not folklore).
5. Expose **utilization, fragmentation, audit, and Prometheus** signals operators need.
6. Support **IPv4 and IPv6** (single-family pools) without materializing huge address sets.

### Non-goals

- Full DDI (DNS/DHCP), inventory/DCIM, or org-wide resource discovery.
- Active-active multi-region allocation of the **same** pool (document only).
- Dual-stack in one pool; claiming knowledge of AWS internal fabric IPAM.
- Replacing production AWS VPC IPAM; this is a portfolio / interview design.
- AWS CDK deploy as a v1 requirement (stretch only per project preferences).

---

## 2. Requirements

### Functional

| ID | Requirement |
| --- | --- |
| F1 | Create root and child pools (`parent_id`, CIDR ⊆ parent, same address family). |
| F2 | Allocate by exact CIDR **or** by prefix length (exactly one). |
| F3 | Release with optional per-pool cooldown (`ACTIVE` → `COOLING` → `RELEASED`). |
| F4 | Idempotent allocate via `Idempotency-Key` (replay returns original body). |
| F5 | Lookup who owns an IP; list free blocks; utilization + fragmentation. |
| F6 | Append-only audit for pool create / allocate / release. |
| F7 | Pluggable lock strategies: advisory (default), pessimistic, optimistic. |
| F8 | Pluggable allocate-by-size: first-fit (default), buddy. |
| F9 | IPv4 and IPv6; mixed-family requests → 422. |
| F10 | API key auth on mutating routes; CLI client that only calls the REST API. |

### Non-functional

| ID | Requirement | How we prove it |
| --- | --- | --- |
| N1 | Zero overlapping live allocation pairs under stress | 50×200 concurrency + SQL overlap query = 0 |
| N2 | GiST exclusion rejects overlaps even if app races | Testcontainers `23P01` tests |
| N3 | Prefer refuse/error over silent double-allocate (CP within pool) | Design + stress outcomes |
| N4 | Publish measured lock throughput and fragmentation | `docs/locking-benchmark.md`, `docs/allocator-benchmark.md` |
| N5 | IPv6 `/64` utilization without `long` overflow | `BigInteger` address counts |
| N6 | Demo observability stack | Compose: Prometheus + Grafana; 80% util alert |

Sizing **inspiration** from public AWS IPAM quotas (not a commitment of this service): ~550k allocations/pool, pool depth 10, 50 CIDRs/pool, 50 pools/scope ([Quotas for your IPAM](https://docs.aws.amazon.com/vpc/latest/ipam/quotas-ipam.html)).

---

## 3. API overview

Inspired by AWS `AllocateIpamPoolCidr` field shapes and NetBox/phpIPAM “next free” *as a single write*, never a two-step client race.

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/v1/pools` | Create root or child pool |
| `GET` | `/v1/pools/{id}` | Pool + nested utilization |
| `POST` | `/v1/pools/{id}/allocations` | Allocate (`cidr` **xor** `prefixLength`) |
| `GET` | `/v1/pools/{id}/free-blocks` | Free half-open ranges |
| `GET` | `/v1/pools/{id}/utilization` | Util % / largest free / frag index |
| `GET` | `/v1/pools/{id}/audit` | Pool audit trail |
| `GET` | `/v1/allocations?ip=` | Who owns this IP |
| `DELETE` | `/v1/allocations/{id}` | Release (honors cooldown) |
| `GET` | `/v1/allocations/{id}/audit` | Allocation audit trail |
| `GET` | `/actuator/prometheus` | Metrics scrape |

**Headers:** `X-API-Key` on writes; `Idempotency-Key` on allocate (unique per pool).

**Status mapping (selected):**

| HTTP | When |
| --- | --- |
| 201 / 200 | Create vs idempotent replay |
| 409 | Overlap / sibling conflict / optimistic retry exhaustion (`23P01`) |
| 422 | Outside pool, invalid prefix, pool exhausted, family mismatch |
| 401 | Missing/invalid API key on mutate |

**AWS mapping (inspired by, not identical):**

| AWS VPC IPAM | This service |
| --- | --- |
| Scope | Namespace concept (pools are the uniqueness domain today) |
| Nested pools + locale | `pool` tree (`parent_id`) |
| `NetmaskLength` / `Cidr` | `prefixLength` / `cidr` |
| `ClientToken` | `Idempotency-Key` |
| `PreviewNextCidr` | Free-blocks + utilization (preview flag can be added later) |
| Strong consistency on allocate | GiST EXCLUDE + lock strategy |

---

## 4. Data model

### Hierarchy

```text
Root pool (e.g. 10.0.0.0/8 or 2001:db8:a::/48)
  └── Child pool (region / DC / pod)
        └── Allocations (leaf subnets: /26, /64, …)
```

Sibling pools and live allocations in the same pool must not overlap. Child CIDR must be contained in parent (`<<=`) and same family — enforced in the service under the parent’s lock domain; Postgres rejects unaligned `cidr` host bits.

### Tables (Flyway)

1. **`pool`** — `id`, `parent_id`, `cidr`, `name`, `version`, `cooldown_seconds` (default **0**), sibling GiST exclusion.
2. **`allocation`** — `pool_id`, `cidr`, `status` (`ACTIVE` / `COOLING` / `RELEASED`), `released_at` / `reusable_after`, unique `(pool_id, idempotency_key)`.
3. **`audit_event`** — append-only `POOL_CREATED` / `ALLOCATION_CREATED` / `ALLOCATION_RELEASED`.

### GiST exclusion (hard invariant)

```sql
CREATE EXTENSION IF NOT EXISTS btree_gist;

CONSTRAINT allocation_no_overlap
  EXCLUDE USING gist (
    pool_id WITH =,
    cidr    inet_ops WITH &&
  )
  WHERE (status <> 'RELEASED');
```

| Piece | Why |
| --- | --- |
| `&&` + **`inet_ops`** | Must name `inet_ops` — it is not the default GiST opclass for inet/cidr |
| `btree_gist` | Allows scalar `pool_id WITH =` in the same exclusion constraint |
| `WHERE status <> 'RELEASED'` | Soft-delete / cooldown still occupies space until reusable |

`COOLING` rows remain in the exclusion set until `reusable_after`; they flip to `RELEASED` on the next allocate / free-blocks / utilization for that pool.

SQLSTATE **`23P01`** (`exclusion_violation`) → HTTP 409 or optimistic retry.

---

## 5. Allocation algorithms

Alignment follows CIDR rules (RFC 4632): an IPv4 `/n` starts on a multiple of \(2^{32-n}\); IPv6 similarly on \(2^{128-n}\).

### First-fit (default)

Sort live (`ACTIVE`+`COOLING`) blocks; walk gaps; align gap start upward; take the first candidate that fits the requested prefix length. Deterministic “next free” behavior (phpIPAM / NetBox intuition). Cost O(n) in live allocations.

### Buddy (optional)

Power-of-two split of free buddy blocks; free lists by size; coalesce buddies on release when space is `RELEASED` (not `COOLING`). Analogous to Linux page buddy / Knuth §2.5. Better under mixed sizes + churn when buddies actually free.

GCP documents the same industry trade-off (`FIRST_AVAILABLE` vs `FIRST_SMALLEST_FITTING` vs random) — fragmentation vs concurrency ([Internal ranges](https://docs.cloud.google.com/vpc/docs/internal-ranges)).

### Measured fragmentation

Harness: `AllocatorFragmentationBenchmarkTest` on agent VM, Postgres 16 Testcontainers, Java 21, Spring Boot 3.4.1, advisory locking. Generated `2026-11-19T16:56:54Z`. Full write-up: repo `docs/allocator-benchmark.md`.

**Workload A** — pool `10.60.0.0/16`, 500 mixed allocate/release, prefixes `/28`–`/23`, seed `9`, then 16× `/20` probes:

| Allocator | Alloc OK | Releases | Live | Util % | Largest free | Frag index | Large `/20` OK |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| first-fit | 277 | 223 | 66 | 88.4033 | 3328 (`/21`) | **0.5621** | 12/16 |
| buddy | 277 | 223 | 67 | 94.6533 | 2048 (`/21`) | **0.4155** | **13/16** |

Overlapping live pairs: **0** for both. Frag index = `1 - largestFree / totalFree` (lower is better).

**Workload B (checkerboard):** fill `/24` with `/28`s, release odds, probe `/27` — both get **0** `/27` successes and frag **0.8750**. Coalesce needs a free **buddy**, not merely total free space.

**Production default:** first-fit. Switch buddy for demos / mixed-churn experiments via `IPAM_ALLOCATOR_STRATEGY=buddy`.

---

## 6. Concurrency & correctness

### Two layers

1. **Always on:** GiST `EXCLUDE` → overlap is impossible even with allocator bugs or a missed lock path.
2. **Pluggable `AllocationLockStrategy`:** keep exclusion from becoming the common latency path.

| Strategy | Mechanism | Best for |
| --- | --- | --- |
| **Advisory (default)** | `pg_advisory_xact_lock` hashed from pool UUID | Hot pools; no pool-row contention; PgBouncer-friendly TX locks |
| **Pessimistic** | `SELECT … FROM pool WHERE id=? FOR UPDATE` | Simple demos |
| **Optimistic** | No pre-lock; on `23P01`/`40P01` recompute next candidate, capped retries | Many cold pools / low contention |

### NetBox race lesson (interview gold)

| Issue | What happened | Lesson |
| --- | --- | --- |
| [#2519](https://github.com/netbox-community/netbox/issues/2519) | 16 concurrent “available-ips” POSTs duplicated addresses | Check-then-insert races; fixed with **advisory locks** ([PR #3726](https://github.com/netbox-community/netbox/pull/3726)) |
| [#3475](https://github.com/netbox-community/netbox/issues/3475) | Same race | Duplicate of #2519 |
| [#10282](https://github.com/netbox-community/netbox/issues/10282) | Direct create of the same IP still duplicated | Lock **all** writers into the uniqueness domain |

We go one step further than historical NetBox: advisory serialization **plus** GiST exclusion so a missed path cannot corrupt data. We never expose a client-visible “GET next free → POST create” two-step; the server allocates and inserts in one transaction.

### Stress tests

- Advisory / pessimistic: **50 threads × 200** allocate-by-size (`/30` from `/16`); assert unique CIDRs and SQL overlapping live pairs = **0**.
- Optimistic: narrower fan-in (**4×50**) for CI time; same uniqueness invariant.
- Unique `Idempotency-Key` per request; `CountDownLatch` start gun so threads enter together.

### Measured locking throughput

Harness: `LockingBenchmarkTest`, same agent VM profile. Generated `2026-11-19T16:17:39Z`. Full write-up: repo `docs/locking-benchmark.md`.

| Strategy | Scenario | Threads | Allocations | Wall ms | Allocs/s | Failures | Overlaps |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| advisory | low | 1 | 200 | 375 | **533.3** | 0 | 0 |
| advisory | high | 4 | 200 | 302 | **662.3** | 0 | 0 |
| pessimistic | low | 1 | 200 | 236 | **847.5** | 0 | 0 |
| pessimistic | high | 4 | 200 | 250 | **800.0** | 0 | 0 |
| optimistic | low | 1 | 200 | 201 | **995.0** | 0 | 0 |
| optimistic | high | 4 | 200 | 15297 | **13.1** | 0 | 0 |

**Takeaway:** Optimistic wins cold (~995 allocs/s) and **collapses** under hot-pool contention (~13 allocs/s) as first-fit stampedes the same candidate and GiST/deadlock retries dominate. Advisory and pessimistic stay strong (~530–850 allocs/s). We default to **advisory + EXCLUDE**.

---

## 7. Idempotency & timeouts

Following AWS Builders’ Library / EC2 `ClientToken` / Stripe patterns:

1. Client sends `Idempotency-Key` on allocate.
2. We store `(pool_id, idempotency_key)` **uniquely in the same transaction** as the allocation insert.
3. Replay returns the original allocation with **200** (create is **201**).
4. Different body with the same key is a conflict path (do not silently diverge).

Retries are safe for clients that lose the response. Timeouts and backoff with jitter belong on the **client**; the service prefers fail-closed (409 / 422 / 503-style refusal) over divergent writes. Optimistic mode caps GiST-conflict retries (`IPAM_LOCKING_OPTIMISTIC_MAX_RETRIES`, default 64) to avoid unbounded storms.

Release cooldown (default **0**, per-pool) avoids immediate reuse races with in-flight network programming — `COOLING` still occupies the exclusion constraint.

---

## 8. CAP / consistency

| Concern | Choice | Rationale |
| --- | --- | --- |
| Allocate within a pool | **CP** | Overlap is catastrophic; refuse / retry rather than AP divergent writes |
| Across pools | Natural partition | Allocations never cross pool boundaries → shard by top-level pool / region |
| Utilization / free-blocks reads | May be eventually consistent on replicas | Label them; do not use replica lag for the allocate decision |
| Hierarchy delegation | Static stability | Coarse global→region pools; regions keep allocating if a global planner is down |

AWS documents strong consistency for `AllocateIpamPoolCidr`; we match that *intent* with Postgres primary + exclusion, not with multi-master conflict resolution.

---

## 9. Scale & evolution

### What scales today

- Uniqueness domain = **one pool** on one Postgres primary.
- Locking serializes allocators **per pool**, so many cold pools scale horizontally in request volume; one hot pool is intentionally single-file (advisory) or retry-bound (optimistic).
- IPv6 never enumerates `2^64` hosts — gap/buddy math + lazy streams; utilization uses `BigInteger`.

### Quota-inspired sizing (public AWS numbers as load-test targets)

Use published quotas as **scenario sizes**, not SLAs we claim to hit:

- Depth ≤ 10 nested pools; many small leaf allocations rather than one mega-table of every host.
- Plan for large allocation counts per pool when designing indexes and free-block listing (O(n) gap walk → consider segment trees / buddy free lists as n grows).

### Sharding sketch (future)

1. Shard by **region / top-level pool** (each shard owns disjoint CIDR space).
2. Keep allocate CP **inside** a shard; cross-shard is planning, not a single TX.
3. Do **not** attempt active-active writers on the same pool without a distributed exclusion story stronger than app locks.

### Nesting depth

Service checks child ⊆ parent. Deep trees (region → DC → pod → rack) mirror fabric addressing practice (RFC 7938 Clos context; Meta fabric / Jupiter as public Clos narratives). Prefer IPv6 nibble boundaries `/48→/52→/56→/60→/64` (RIPE-690 / RFC 6177–7421 guidance).

### Failure modes

| Failure | Behavior |
| --- | --- |
| Pool exhausted | 422; no partial overlap |
| GiST conflict | 409 or optimistic retry then 409 |
| DB primary down | Allocate unavailable (CP); clients retry with same idempotency key |
| Stale replica read | May show lagging util; allocate still hits primary |
| Allocator bug | Exclusion still rejects overlap |

---

## 10. Observability & audit

| Signal | Detail |
| --- | --- |
| `ipam_allocation_total` | Counter tagged `strategy`, `outcome` (`created` / `replay` / `error`) |
| `ipam_allocation_latency_seconds` | Timer/histogram by strategy + outcome |
| `ipam_allocation_release_total` | Successful releases |
| `ipam_pool_utilization_percent` | Gauge per `pool_id` |
| `ipam_pool_fragmentation_index` | Gauge; `1 - largest_free / total_free` |
| `ipam_pool_utilization_high_total` | Counter when util **crosses** 80% (re-arms below 80%) |

On 80% crossing we also log `IPAM_UTILIZATION_ALERT`. Compose stack: app + Postgres + Prometheus + Grafana **IPAM Overview** dashboard. Audit APIs: `GET …/audit` for pool and allocation. Details: repo `docs/observability.md`.

---

## 11. Alternatives considered

| Alternative | Why not (or why later) |
| --- | --- |
| App-only uniqueness / triggers for overlap | Triggers see their own snapshot; races remain — need a **constraint** |
| GET available + POST create | Classic NetBox-operator class race; always allocate in one TX |
| SERIALIZABLE as sole guard | Turns contention into `40001` abort storms; measure before adopting |
| Optimistic-only locking | Fast cold (~995/s) but ~13/s under 4-thread hot pool in our bench |
| Best-fit only | Better frag in theory; we ship first-fit + buddy with measured table |
| DynamoDB conditional writes | Valid essay; Postgres `cidr`+GiST is the portfolio centerpiece |
| Dual-stack one pool | Family mismatch complexity; single-family pools are clearer |
| Full Infoblox/NetBox product scope | Out of scope; we copy allocation patterns only |
| Claiming AWS internal DC IPAM | Not public; phrase as Clos/VPC-IPAM-inspired fabric addressing |

---

## 12. Interview FAQ / talking points

**Q: Why is overlap a DB constraint, not just a lock?**  
A: Locks protect the happy path you remember to take. NetBox #10282 showed other create paths still raced. Exclusion is the safety net (`23P01`) even if a future code path forgets the lock.

**Q: Why advisory over `FOR UPDATE`?**  
A: Both serialize well in our bench (~530–850 allocs/s). Advisory avoids contending with pool metadata row updates and matches the NetBox fix pattern; TX-scoped locks release cleanly with commit/rollback.

**Q: When would you use optimistic?**  
A: Many pools, low per-pool contention. Our numbers: ~995 allocs/s single-threaded vs ~13 allocs/s at 4 threads on one hot pool — data-driven default is advisory.

**Q: CAP?**  
A: Allocate is CP within a pool. Availability comes from retries + idempotency keys, not from accepting divergent CIDRs. Reads/util can be AP-ish on replicas if labeled.

**Q: How do you test correctness?**  
A: Property tests (jqwik) on CIDR math; Testcontainers proving exclusion; latch stress with unique keys; SQL `COUNT` of overlapping live pairs must be 0; separate locking and fragmentation benchmarks with published numbers.

**Q: IPv6 `/64`?**  
A: Address counts are `BigInteger`. Allocators never materialize \(2^{64}\) hosts. Pools are single-family; mixed → 422. Prefer nibble-aligned hierarchy ending at `/64` leaves.

**Q: Inspired by AWS — what exactly?**  
A: Nested pools, allocate by size or CIDR, client token semantics, strong consistency on allocate, public quota numbers as sizing inspiration. We do **not** claim to mirror unpublished internal fabric IPAM.

**STAR hooks:** Dive Deep on NetBox races + GiST; Are Right A Lot via locking/fragmentation benches; Highest Standards via 50-thread + SQL invariant; Ownership via idempotency, cooldown, 80% alerts.

---

## 13. Appendix — resume-bullet lines (real numbers)

Use only figures from measured harnesses / shipped tests:

- Built a Java 21 / Spring Boot IPAM REST service with PostgreSQL GiST `EXCLUDE … inet_ops WITH &&` so live allocations in a pool cannot overlap (`23P01` → 409); Testcontainers + concurrency stress assert **0** overlapping pairs.
- Benchmarked three locking strategies on Postgres 16: optimistic **~995 allocs/s** cold vs **~13 allocs/s** under 4-thread hot-pool contention; advisory **~533–662 allocs/s** and pessimistic **~800–848 allocs/s** stayed strong — defaulted to **advisory + EXCLUDE**.
- Ran **50×200** allocate-by-size stress (advisory/pessimistic) with unique idempotency keys and a start-gun barrier; SQL overlap invariant = **0**.
- Compared first-fit vs buddy under mixed allocate/release (500 ops, `/28`–`/23` on `10.60.0.0/16`): buddy frag index **0.4155** vs first-fit **0.5621**, large `/20` success **13/16** vs **12/16**; kept first-fit as production default.
- Shipped allocate-by-size/CIDR, release cooldown, `Idempotency-Key` replay (200 vs 201), free-blocks, who-owns-IP, audit log, Micrometer/Prometheus, and **80%** utilization crossing alerts.
- Extended the same API to IPv6 (`/48` pools → `/64` leaves) with `BigInteger` utilization and no huge address materialization; mixed-family requests return **422**.

---

## 14. Implementation status (repo)

| Layer | Status |
| --- | --- |
| IPv4/IPv6 CIDR math + first-fit + buddy | Shipped |
| Pools, allocate, GiST EXCLUDE, release, idempotency | Shipped |
| Pluggable locks + stress + locking benchmark | Shipped |
| Audit, utilization, Prometheus/Grafana compose | Shipped |
| Picocli CLI module (REST-only client) | Shipped |
| AWS CDK (ECS Fargate + RDS + ALB) | Stretch — shipped (`infra/`, `docs/aws-deploy.md`) |

**Stack (locked):** Java 21 · Spring Boot · Spring JDBC + Flyway · PostgreSQL 16+ · API key auth · per-pool cooldown default 0 · default advisory lock · default first-fit allocator.

Benchmark sources of truth: [`locking-benchmark.md`](locking-benchmark.md), [`allocator-benchmark.md`](allocator-benchmark.md).
