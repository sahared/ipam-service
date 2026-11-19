# Allocation locking benchmark

Measured on the agent VM with Testcontainers PostgreSQL 16 (`postgres:16-alpine`),
Java 21, Spring Boot 3.4.1. Custom timing harness (not JMH):
`LockingBenchmarkTest`.

**Re-run:**

```bash
mvn -Dtest=LockingBenchmarkTest test
# writes target/locking-benchmark-results.md
```

GiST `EXCLUDE … inet_ops WITH &&` is enabled for every strategy. The pluggable
lock only changes how allocate-by-size serializes (or retries) before insert.

## Workload

| Scenario | Threads | Allocations | Pool | Prefix |
| --- | ---: | ---: | --- | ---: |
| Low contention | 1 | 200 | `10.40.0.0/16` | `/30` |
| Higher contention | 4 | 200 | `10.41.0.0/16` | `/30` |

Unique `Idempotency-Key` per request. After each run: success count == expected,
SQL overlapping live pairs == 0.

## Results (this run)

Generated: `2026-11-19T16:17:39Z` (UTC) ≈ **11:17 AM America/New_York**

| Strategy | Scenario | Threads | Allocations | Wall ms | Allocs/s | Failures | Overlaps |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| advisory | low | 1 | 200 | 375 | 533.3 | 0 | 0 |
| advisory | high | 4 | 200 | 302 | 662.3 | 0 | 0 |
| pessimistic | low | 1 | 200 | 236 | 847.5 | 0 | 0 |
| pessimistic | high | 4 | 200 | 250 | 800.0 | 0 | 0 |
| optimistic | low | 1 | 200 | 201 | 995.0 | 0 | 0 |
| optimistic | high | 4 | 200 | 15297 | 13.1 | 0 | 0 |

## Takeaways

1. **Optimistic wins on a cold/single-threaded pool** (~995 allocs/s here) — no
   pre-lock cost.
2. **Optimistic collapses under even modest hot-pool contention** (~13 allocs/s at
   4 threads) — first-fit stampedes the same candidate; GiST exclusion + deadlock
   retries dominate. Candidate-skip helps correctness; it does not restore
   throughput.
3. **Advisory and pessimistic stay strong** from 1→4 threads in this profile
   (~530–850 allocs/s). Prefer **advisory** in production: serializes allocators
   without contending on the pool row (NetBox lesson), while GiST remains the
   hard safety net.
4. Larger 50-thread stress (advisory/pessimistic 50×200) still yields **0 overlaps**;
   optimistic stress uses a narrower fan-in (4×50) for CI time while asserting the
   same uniqueness invariant.

## Selecting a strategy

```bash
IPAM_LOCKING_STRATEGY=advisory    # default
IPAM_LOCKING_STRATEGY=pessimistic
IPAM_LOCKING_STRATEGY=optimistic
IPAM_LOCKING_OPTIMISTIC_MAX_RETRIES=128
```

See README for API/config details and stress-test commands.
