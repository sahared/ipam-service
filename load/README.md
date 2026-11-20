# Load tests (k6)

HTTP load against a **running** IPAM service (compose, local Maven, or ALB).
This does **not** start Postgres or the app for you.

## Prerequisites

1. [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/) installed locally.
2. IPAM listening (e.g. `docker compose up --build` or `mvn -pl service spring-boot:run`).
3. A pool with enough free space for the scenario (hot-pool allocate-by-size).

Create a large pool first so concurrent `/30` allocations do not exhaust immediately:

```bash
export IPAM_API_KEY=dev-api-key-change-me
export IPAM_BASE_URL=http://localhost:8080

POOL_ID=$(curl -sS -X POST "$IPAM_BASE_URL/v1/pools" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"k6-root","cidr":"10.50.0.0/16","cooldownSeconds":0}' \
  | jq -r .id)

echo "POOL_ID=$POOL_ID"
```

## Run

From the repo root:

```bash
k6 run \
  -e IPAM_BASE_URL=http://localhost:8080 \
  -e IPAM_API_KEY=dev-api-key-change-me \
  -e IPAM_POOL_ID="$POOL_ID" \
  load/allocate.js
```

### Environment variables

| Variable | Required | Default | Purpose |
| --- | --- | --- | --- |
| `IPAM_BASE_URL` | no | `http://localhost:8080` | Service base URL (no trailing slash) |
| `IPAM_API_KEY` | no | `dev-api-key-change-me` | Sent as `X-API-Key` |
| `IPAM_POOL_ID` | **yes** | — | Pool UUID to allocate from |
| `IPAM_PREFIX_LENGTH` | no | `30` | Allocate-by-size prefix |
| `IPAM_OWNER` | no | `k6-load` | `owner` field on allocate |
| `IPAM_VUS` | no | `10` | Virtual users (constant-vus) |
| `IPAM_DURATION` | no | `30s` | Scenario duration |
| `IPAM_SLEEP` | no | `0.05` | Sleep seconds between iterations |

### Heavier hot-pool example

```bash
k6 run \
  -e IPAM_BASE_URL=http://localhost:8080 \
  -e IPAM_API_KEY=dev-api-key-change-me \
  -e IPAM_POOL_ID="$POOL_ID" \
  -e IPAM_VUS=50 \
  -e IPAM_DURATION=60s \
  load/allocate.js
```

Custom metrics: `ipam_allocate_ok`, `ipam_allocate_fail`, `ipam_allocate_duration_ms`,
`ipam_allocate_success`. Default thresholds: HTTP failure rate &lt; 5%, allocate success &gt; 95%.

## Notes

- Each iteration uses a unique `Idempotency-Key` so retries are not masked as replays.
- Prefer a `/16` (or larger) pool for `/30` loads; exhaustion returns **422** and fails thresholds.
- Unit / integration correctness remains in Maven + Testcontainers; k6 is for HTTP throughput and latency under load.
- Gatling is optional — k6 covers the portfolio load-script need.
