# IPv6 usage

IPv6 pools and allocations use the same REST API as IPv4. Postgres `cidr` already
stores both families; the service layer validates family, alignment, and containment
in pure Java before insert. GiST `EXCLUDE … inet_ops WITH &&` remains the
non-overlap safety net.

## Creating an IPv6 pool

```bash
curl -sS -X POST http://localhost:8080/v1/pools \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -d '{"name":"dc1-v6","cidr":"2001:db8:a::/48","cooldownSeconds":0}'
```

Prefer nibble-aligned fabric hierarchy (`/32` → `/48` → `/52` → `/56` → `/60` → `/64`).
Minimum practical leaf for most rack/VLAN use is **`/64`**.

## Allocate by size (rack `/64`)

```bash
curl -sS -X POST http://localhost:8080/v1/pools/<pool-uuid>/allocations \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $IPAM_API_KEY" \
  -H "Idempotency-Key: rack-1" \
  -d '{"prefixLength":64,"owner":"rack-a","reason":"leaf /64"}'
```

First-fit (default) and buddy (`IPAM_ALLOCATOR_STRATEGY=buddy`) both work for IPv6.
Buddy splits are power-of-two prefix deltas (`/n` → two `/(n+1)`); typical nibble
steps still allocate correctly by successive splits.

## Mixed families

A pool is single-family. Requests that mix families return **422**
`Address family mismatch`:

- IPv4 allocation into an IPv6 pool (or the reverse)
- IPv4 child pool under an IPv6 parent (or the reverse)

Dual-stack in one pool is intentionally out of scope.

## Utilization and address counts

IPv6 address counts use `BigInteger` (a `/64` is `2^64` addresses — overflows
`long`). Utilization percent and fragmentation are still doubles derived from
prefix-based gap math. Free-block listing and allocators **never** materialize
`2^64` host addresses; `listAlignedChildren` refuses huge expansions and callers
should use first-fit / buddy / lazy `alignedChildren` streams instead.

## Limits

| Concern | Behavior |
| --- | --- |
| Host bits / alignment | Rejected like IPv4 (and by Postgres `cidr`) |
| Prefix range | `[0, 128]` (child must be ≥ parent) |
| Huge child enumeration | `listAlignedChildren` capped; streams are lazy |
| Who-owns IP | `GET /v1/allocations?ip=2001:db8:a:10::1` |
