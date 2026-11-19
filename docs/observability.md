# Observability — metrics, audit, utilization alerts

## Prometheus scrape

Spring Boot Actuator exposes Prometheus text format at:

```text
GET /actuator/prometheus
```

With the bundled compose stack, Prometheus scrapes `ipam:8080/actuator/prometheus` every 15s
(see `docker/prometheus/prometheus.yml`).

### Key metrics

| Metric | Type | Tags | Meaning |
| --- | --- | --- | --- |
| `ipam_allocation_total` | counter | `strategy`, `outcome` | Allocate attempts (`created` / `replay` / `error`) |
| `ipam_allocation_latency_seconds` | timer/histogram | `strategy`, `outcome` | Allocate latency |
| `ipam_allocation_release_total` | counter | `strategy` | Successful releases |
| `ipam_pool_utilization_percent` | gauge | `pool_id` | % of pool addresses occupied (ACTIVE+COOLING) |
| `ipam_pool_fragmentation_index` | gauge | `pool_id` | `1 - largest_free / total_free` (1 when full) |
| `ipam_pool_utilization_high_total` | counter | — | Times a pool **crossed** the 80% threshold |

`strategy` is the configured lock strategy (`advisory` / `pessimistic` / `optimistic`).

## Alerting at 80% utilization

The service emits a clear signal when a pool first crosses **80%**:

1. **Log event** (searchable): `IPAM_UTILIZATION_ALERT poolId=… utilizationPercent=…`
2. **Counter** `ipam_pool_utilization_high_total` increments once per crossing (re-arms when util drops back below 80%).
3. **Gauge** `ipam_pool_utilization_percent` stays at the live value for continuous alerting.

### Example Prometheus alert rules

```yaml
groups:
  - name: ipam
    rules:
      - alert: IpamPoolHighUtilization
        expr: ipam_pool_utilization_percent >= 80
        for: 2m
        labels:
          severity: warning
        annotations:
          summary: "IPAM pool {{ $labels.pool_id }} utilization {{ $value }}% ≥ 80%"

      - alert: IpamPoolUtilizationCrossing
        expr: increase(ipam_pool_utilization_high_total[5m]) > 0
        labels:
          severity: warning
        annotations:
          summary: "IPAM pool crossed 80% utilization in the last 5m"
```

## Local demo (compose)

```bash
docker compose up --build
```

| Service | URL |
| --- | --- |
| IPAM API | http://localhost:8080 |
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (admin / admin) |

Grafana auto-provisions the **IPAM Overview** dashboard from
`docker/grafana/dashboards/ipam-overview.json`.

## Audit API

Append-only `audit_event` rows for `POOL_CREATED`, `ALLOCATION_CREATED`, `ALLOCATION_RELEASED`
(who / when / reason / ticket / detail).

```bash
GET /v1/pools/{poolId}/audit?limit=50
GET /v1/allocations/{allocationId}/audit?limit=50
```

## Utilization API

`GET /v1/pools/{id}` includes a nested `utilization` object. Dedicated:

```bash
GET /v1/pools/{id}/utilization
```

Fields: `utilizationPercent`, `largestFreeBlockAddresses`, `largestFreeBlockPrefixLength`,
`largestFreeBlockCidr`, `fragmentationIndex`, plus address counts.
