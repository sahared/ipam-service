# Resume bullets (measured)

Use only figures from this repo’s harness docs — do not invent latency or throughput.
Sources: [`locking-benchmark.md`](locking-benchmark.md), [`allocator-benchmark.md`](allocator-benchmark.md), concurrency stress tests, design/README.

---

- Built a **Java 21 / Spring Boot** Fabric IPAM REST service with PostgreSQL GiST `EXCLUDE … inet_ops WITH &&` so live allocations in a pool cannot overlap (`23P01` → HTTP 409); Testcontainers + latch concurrency stress assert **0** overlapping live pairs.
- Benchmarked three locking strategies on Postgres 16: optimistic **~995 allocs/s** cold vs **~13 allocs/s** under **4-thread** hot-pool contention; advisory **~533–662 allocs/s** and pessimistic **~800–848 allocs/s** stayed strong — defaulted to **advisory + EXCLUDE** ([`locking-benchmark.md`](locking-benchmark.md)).
- Ran **50 × 200** allocate-by-size stress (advisory/pessimistic; unique `Idempotency-Key` + start-gun barrier) with SQL overlap invariant = **0**; optimistic stress uses a narrower fan-in (**4 × 50**) for CI time while asserting the same uniqueness invariant.
- Compared first-fit vs buddy under mixed allocate/release (**500** ops, `/28`–`/23` on `10.60.0.0/16`): buddy frag index **0.4155** vs first-fit **0.5621**, large `/20` success **13/16** vs **12/16**; kept first-fit as production default ([`allocator-benchmark.md`](allocator-benchmark.md)).
- Shipped allocate-by-size/CIDR, release cooldown, `Idempotency-Key` replay (200 vs 201), free-blocks, who-owns-IP, audit log, Micrometer/Prometheus, and **80%** utilization crossing alerts — plus IPv6 (`/48` → `/64`) with `BigInteger` utilization and no huge address materialization.
- Portfolio polish: multi-module Maven CI (`mvn test`, Testcontainers on GitHub Actions), k6 allocate load script under `load/`, and optional AWS CDK (ECS Fargate + RDS) with credential-free `cdk synth`.
