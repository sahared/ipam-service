# IPAM demo walkthrough (~15–20 minutes)

Interview-friendly script for [sahared/ipam-service](https://github.com/sahared/ipam-service). Commands match the repo README, `docker-compose.yml`, and `cli` module (`ipam-cli-0.1.0-SNAPSHOT.jar`). Prefer the CLI; curl equivalents are included where useful.

**Defaults used throughout**

| Item | Value |
| --- | --- |
| API | `http://localhost:8080` |
| Auth header | `X-API-Key: dev-api-key-change-me` |
| Idempotency header | `Idempotency-Key` |
| CLI jar | `cli/target/ipam-cli-0.1.0-SNAPSHOT.jar` |
| Locking (compose) | `advisory` (`IPAM_LOCKING_STRATEGY`) |
| Allocator | `first-fit` (default; switchable to `buddy`) |

---

## 1. Prerequisites (~1 min)

- **JDK 21+**
- **Maven 3.8+**
- **Docker** (compose stack + Testcontainers)

```bash
java -version    # 21+
mvn -version
docker version
```

Clone and enter the repo:

```bash
git clone https://github.com/sahared/ipam-service.git
cd ipam-service
```

---

## 2. Start the stack (~2–3 min)

Full observability demo (Postgres 16 + IPAM + Prometheus + Grafana):

```bash
docker compose up --build
```

Wait until the `ipam` container is healthy / listening. In another terminal:

```bash
curl -sS http://localhost:8080/actuator/health
```

| Service | URL |
| --- | --- |
| IPAM | http://localhost:8080 |
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (`admin` / `admin`) — **IPAM Overview** dashboard |

Optional: app-only without Grafana (`mvn -pl service spring-boot:run` against a local Postgres matching `IPAM_DB_*` defaults). For the interview demo, prefer compose.

---

## 3. Build the CLI (~1 min)

```bash
mvn -pl cli -am package -DskipTests

export IPAM_API_KEY=dev-api-key-change-me
export IPAM_BASE_URL=http://localhost:8080
alias ipam='java -jar cli/target/ipam-cli-0.1.0-SNAPSHOT.jar'

ipam --help
```

Global flags (also via env): `--base-url`, `--api-key`, `--format` / `-f` (`text` \| `json`).

---

## 4. Create root + child pool (IPv4 hierarchy) (~2 min)

```bash
# Root fabric pool (JSON so you can copy $.id)
ROOT=$(ipam pool create --name fabric-root --cidr 10.0.0.0/8 -f json | jq -r .id)
echo "ROOT=$ROOT"

# Child pool under the root (must sit inside parent CIDR)
CHILD=$(ipam pool create --name dc1-pod \
  --cidr 10.1.0.0/16 \
  --parent-id "$ROOT" \
  -f json | jq -r .id)
echo "CHILD=$CHILD"

ipam pool get "$CHILD" -f json | jq '{id,name,cidr,parentId,utilization}'
```

**Talk while creating:** pools are hierarchical and **single-family** (IPv4 or IPv6, not both). Sibling pool CIDRs that overlap get **409** from GiST exclusion on `pool`.

Curl equivalent:

```bash
curl -sS -X POST http://localhost:8080/v1/pools \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"fabric-root","cidr":"10.0.0.0/8","cooldownSeconds":0}'
```

---

## 5. Allocate-by-size and allocate-by-CIDR (~2–3 min)

Allocate from the **child** pool so the hierarchy is visible in the story.

```bash
# By size — first-fit (default) picks the next aligned /26
ipam allocate --pool "$CHILD" --prefix-length 26 --owner team-net \
  --reason "leaf" --ticket NET-1 --idempotency-key leaf-size-1 -f json

# By exact CIDR
ipam allocate --pool "$CHILD" --cidr 10.1.1.0/26 --owner team-net \
  --reason "pinned leaf" --ticket NET-2 -k leaf-exact-1 -f json
```

Provide **exactly one** of `--prefix-length` or `--cidr`. Note allocation `id`, `cidr`, `status` (`ACTIVE`).

Curl:

```bash
curl -sS -X POST "http://localhost:8080/v1/pools/$CHILD/allocations" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: leaf-size-1" \
  -d '{"prefixLength":26,"owner":"team-net","reason":"leaf","ticket":"NET-1"}'
```

---

## 6. Idempotency-Key retry (same result) (~1–2 min)

Replay the **same** key + body. Expect HTTP **200** (replay) vs **201** (create). CLI prints the same allocation payload either way.

```bash
# First call created leaf-size-1; retry returns the original row
ipam allocate --pool "$CHILD" --prefix-length 26 --owner team-net \
  --reason "leaf" --ticket NET-1 --idempotency-key leaf-size-1 -f json

# Optional: watch Prometheus counter for outcome=replay after a scrape
curl -sS http://localhost:8080/actuator/prometheus | grep ipam_allocation_total
```

With curl, compare status codes:

```bash
# create → 201; identical retry → 200
curl -sS -o /tmp/a1.json -w "%{http_code}\n" -X POST \
  "http://localhost:8080/v1/pools/$CHILD/allocations" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: leaf-retry-demo" \
  -d '{"prefixLength":27,"owner":"team-net"}'

curl -sS -o /tmp/a2.json -w "%{http_code}\n" -X POST \
  "http://localhost:8080/v1/pools/$CHILD/allocations" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: leaf-retry-demo" \
  -d '{"prefixLength":27,"owner":"team-net"}'

diff /tmp/a1.json /tmp/a2.json && echo "same allocation body"
```

Unique constraint: `(pool_id, idempotency_key)`.

---

## 7. Force a 409 overlap (~1–2 min)

Allocate an exact CIDR that overlaps an existing live allocation. GiST `EXCLUDE … inet_ops WITH &&` rejects the insert (`23P01` → HTTP **409**).

```bash
# Assume 10.1.1.0/26 is already ACTIVE from step 5
ipam allocate --pool "$CHILD" --cidr 10.1.1.0/26 --owner conflict \
  -k conflict-overlap || true
# → CLI exits 1; stderr shows 409

# Overlapping subset also conflicts
ipam allocate --pool "$CHILD" --cidr 10.1.1.0/28 --owner conflict \
  -k conflict-subset || true
```

Curl (expect `409`):

```bash
curl -sS -w "\nHTTP %{http_code}\n" -X POST \
  "http://localhost:8080/v1/pools/$CHILD/allocations" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: conflict-curl" \
  -d '{"cidr":"10.1.1.0/26","owner":"conflict"}'
```

**Talk:** EXCLUDE is always on. Locking (`advisory` / `pessimistic` / `optimistic`) only serializes allocate work *before* insert — it is not the correctness boundary.

---

## 8. Release + free-blocks / who-owns (~2 min)

```bash
# Capture an allocation id from step 5/6
ALLOC=<allocation-uuid>

ipam lookup --ip 10.1.1.10 -f json
ipam free-blocks "$CHILD" -f json | jq .

ipam release "$ALLOC" -f json
# status → RELEASED when cooldownSeconds=0 (compose default / pool default)

ipam free-blocks "$CHILD" -f json | jq .
ipam lookup --ip 10.1.1.10 -f json   # empty / no ACTIVE cover after release

ipam audit pool "$CHILD" --limit 20 -f json
```

Curl:

```bash
curl -sS "http://localhost:8080/v1/allocations?ip=10.1.1.10"
curl -sS "http://localhost:8080/v1/pools/$CHILD/free-blocks"
curl -sS -X DELETE "http://localhost:8080/v1/allocations/$ALLOC" \
  -H "X-API-Key: $IPAM_API_KEY"
```

**Talk:** free-blocks are half-open ranges (`start`, `endExclusive`, `addressCount`). `COOLING` rows (if `cooldownSeconds` > 0) still participate in EXCLUDE until `reusable_after`.

---

## 9. Optional IPv6 `/64` allocate (~1–2 min)

Same endpoints; pools are single-family. Utilization uses `BigInteger` so `/64` (`2^64`) does not overflow.

```bash
V6=$(ipam pool create --name dc1-v6 --cidr '2001:db8:a::/48' -f json | jq -r .id)

ipam allocate --pool "$V6" --prefix-length 64 --owner rack-a \
  --idempotency-key rack-1 -f json
# → 2001:db8:a::/64 (first-fit)

ipam free-blocks "$V6" -f json | jq '.[0]'
ipam lookup --ip '2001:db8:a::1' -f json
ipam pool get "$V6" -f json | jq .utilization
```

---

## 10. Utilization + Prometheus (+ Grafana) (~2 min)

```bash
ipam pool get "$CHILD" -f json | jq .utilization
# or:
curl -sS "http://localhost:8080/v1/pools/$CHILD/utilization" | jq .

curl -sS http://localhost:8080/actuator/prometheus | \
  grep -E 'ipam_allocation_total|ipam_pool_utilization|ipam_pool_fragmentation|ipam_pool_utilization_high'
```

Open:

- Prometheus: http://localhost:9090 — query e.g. `ipam_allocation_total`
- Grafana: http://localhost:3000 — login `admin` / `admin` → **IPAM Overview** (provisioned from `docker/grafana/dashboards/ipam-overview.json`)

**Talk:** crossing **80%** utilization increments `ipam_pool_utilization_high_total` and logs `IPAM_UTILIZATION_ALERT` (see `docs/observability.md`).

---

## 11. Talking points (while demoing)

Cite only measured figures from this repo’s docs — do not invent latency/throughput.

| Topic | Point | Source |
| --- | --- | --- |
| **EXCLUDE** | GiST `EXCLUDE … inet_ops WITH &&` is the hard non-overlap guard on live allocations (`status <> 'RELEASED'`); `23P01` → HTTP 409 | README / design |
| **Advisory default** | Compose sets `IPAM_LOCKING_STRATEGY=advisory` (`pg_advisory_xact_lock` hashed from pool UUID) — serializes allocators without pool-row contention; EXCLUDE remains the safety net | README, `docker-compose.yml` |
| **Locking numbers** | Optimistic ~**995** allocs/s cold (1 thread) vs ~**13** allocs/s under 4-thread hot pool; advisory ~**533–662** allocs/s; pessimistic ~**800–848** allocs/s — default advisory | [`docs/locking-benchmark.md`](locking-benchmark.md) |
| **Stress** | Advisory/pessimistic **50×200** allocate-by-size: SQL overlapping live pairs = **0**; optimistic stress uses narrower fan-in **4×50** with the same uniqueness invariant | locking-benchmark / resume bullets |
| **Buddy switch** | `IPAM_ALLOCATOR_STRATEGY=buddy` vs default `first-fit`. Mixed 500 ops on `10.60.0.0/16`: buddy frag index **0.4155** vs first-fit **0.5621**; large `/20` success **13/16** vs **12/16**. Keep first-fit as production default | [`docs/allocator-benchmark.md`](allocator-benchmark.md) |
| **Idempotency** | Same `Idempotency-Key` → original allocation (**200** replay vs **201** create) | README |
| **IPv6** | Single-family pools; `/48` → `/64`; no huge address materialization; `BigInteger` utilization | [`docs/ipv6.md`](ipv6.md) |
| **Auth** | Mutating `POST`/`DELETE` require `X-API-Key`; `GET` open for local demo; actuator open for scrape | README |

Optional one-liner to mention buddy without restarting a long demo: restart compose with `IPAM_ALLOCATOR_STRATEGY=buddy` on the `ipam` service, or run locally:

```bash
IPAM_ALLOCATOR_STRATEGY=buddy mvn -pl service spring-boot:run
```

---

## 12. Teardown (~1 min)

```bash
# Stop compose (add -v to drop the Postgres volume)
docker compose down

# Optional: remove CLI alias / env from the shell session
unalias ipam 2>/dev/null || true
unset IPAM_API_KEY IPAM_BASE_URL ROOT CHILD V6 ALLOC
```

If you used the AWS CDK stretch stack instead of compose, teardown is `cd infra && npx cdk destroy` (see `docs/aws-deploy.md`) — watch costs while that stack is up.

---

## Timing cheat sheet

| Step | ~Minutes |
| --- | ---: |
| Prerequisites + clone | 1 |
| `docker compose up --build` | 2–3 |
| Build CLI | 1 |
| Root + child pools | 2 |
| Allocate size + CIDR | 2–3 |
| Idempotency retry | 1–2 |
| 409 overlap | 1–2 |
| Release / free-blocks / lookup | 2 |
| Optional IPv6 | 1–2 |
| Utilization / Prometheus / Grafana | 2 |
| Talking points (woven in) | — |
| Teardown | 1 |
| **Total** | **~15–20** |

---

## Quick reference — CLI commands

```text
ipam pool create|get
ipam allocate [--prefix-length N | --cidr CIDR] --pool UUID --owner …
ipam release <allocation-uuid>
ipam lookup --ip <addr>
ipam free-blocks <pool-uuid>
ipam audit pool|allocation <uuid> [--limit N]
```
