# Allocator fragmentation benchmark

Measured on the agent VM with Testcontainers PostgreSQL 16 (`postgres:16-alpine`),
Java 21, Spring Boot 3.4.1. Custom harness (not JMH):
`AllocatorFragmentationBenchmarkTest`.

**Re-run:**

```bash
mvn -Dtest=AllocatorFragmentationBenchmarkTest test
# writes target/allocator-benchmark-results.md
```

GiST `EXCLUDE … inet_ops WITH &&` is enabled for every run. Locking stays
**advisory**. Only `ipam.allocator.strategy` changes (`first-fit` vs `buddy`).

Fragmentation index = `1 - (largestFreeAddresses / totalFreeAddresses)` from
`UtilizationCalculator` (contiguous free ranges). Lower is better. Largest free
prefix is the biggest aligned CIDR that still fits in a free gap.

## Workload A — mixed allocate/release

| Parameter | Value |
| --- | --- |
| Pool | `10.60.0.0/16` |
| Operations | 500 mixed allocate/release |
| Prefix mix | `/28`, `/27`, `/26`, `/25`, `/24`, `/23` |
| RNG seed | `9` (chosen because layouts diverge; seed `42` with `/28`–`/24` only was identical) |
| Release | 45% chance after warm-up when live allocations exist |
| Large probes | 16 × `/20` after the mixed phase |

## Results (this run)

Generated: `2026-11-19T16:56:54Z` (UTC)

| Allocator | Alloc OK | Alloc fail | Releases | Live | Util % | Largest free addrs | Largest free prefix | Frag index | Large `/20` OK | Large `/20` fail |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| first-fit | 277 | 0 | 223 | 66 | 88.4033 | 3328 | `/21` | 0.5621 | 12 | 4 |
| buddy | 277 | 0 | 223 | 67 | 94.6533 | 2048 | `/21` | 0.4155 | 13 | 3 |

Overlapping live pairs (SQL invariant): **0** for both.

## Workload B — checkerboard (same occupied set)

Fill a `/24` with `/28`s via each algorithm, release odd indices, probe `/27`.

| Allocator | `/28` allocated | Released (odds) | `/27` OK | Largest free addrs | Frag index |
| --- | ---: | ---: | ---: | ---: | ---: |
| first-fit | 16 | 8 | 0 | 16 | 0.8750 |
| buddy | 16 | 8 | 0 | 16 | 0.8750 |

Both see the same holes: free `/28` gaps are not adjacent, so neither can place a
`/27`. Buddy coalesce only helps when a block’s **buddy** is also free (respecting
`COOLING` / `RELEASED` occupancy in the service path).

## Takeaways

1. **Default stays `first-fit`** — simple, deterministic, matches “next free”
   intuition; still correct under GiST + advisory lock.
2. **Buddy can reduce external fragmentation** under mixed sizes + churn (frag
   index **0.42 vs 0.56** here) and slightly improve large-prefix success
   (**13/16 vs 12/16** `/20`s).
3. **Largest contiguous free block is not always better under buddy** after more
   successful large allocations (buddy used more of the pool here → higher util,
   smaller leftover). Prefer frag index + large-prefix success rate for demos.
4. **Not every seed diverges** — power-of-two allocate-by-size often coincides;
   include `/23` (or similar) and a seed that diverges when measuring.
5. Switch for demos / experiments:

```bash
IPAM_ALLOCATOR_STRATEGY=first-fit   # default
IPAM_ALLOCATOR_STRATEGY=buddy
```
