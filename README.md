# ipam-service

Fabric IPAM — a portfolio REST service that allocates non-overlapping IPv4/IPv6 subnets from hierarchical pools.

**Stack (locked):** Java 21 · Spring Boot + Spring JDBC + Flyway (later) · PostgreSQL GiST `EXCLUDE` · API key auth · per-pool cooldown default `0` · AWS CDK stretch only.

This repository is built milestone-by-milestone. Week 1 ships only the pure IPv4 CIDR math library (no Spring Boot app, database, or REST API yet).

## IPv4 CIDR module

Package: [`com.sahared.ipam.cidr`](src/main/java/com/sahared/ipam/cidr)

| Type | Role |
| --- | --- |
| `Ipv4Address` | Dotted-quad parse/format; unsigned compare / add / subtract |
| `Ipv4Cidr` | Network CIDR math used later by gap-walking and buddy allocators |
| `InvalidCidrException` | Invalid syntax, prefix, or host bits set |

`Ipv4Cidr` covers:

- Parse/validate (`10.0.0.0/8`); reject host bits and bad masks
- Network, broadcast, prefix length, address count, netmask
- Containment (CIDR/IP) and overlap detection
- Alignment checks; first / next aligned child inside a parent
- Buddy split into two equal halves
- Enumerate aligned children; gap-walking helpers (`firstAlignedBlockInRange`, `alignedBlocksInRange`, `ceilAligned` / `floorAligned`)
- Edge cases: `/32`, `/0`, last block in a parent, end-of-address-space overflow

Example:

```java
Ipv4Cidr parent = Ipv4Cidr.parse("10.0.0.0/24");
Ipv4Cidr first = parent.firstAlignedChild(26).orElseThrow(); // 10.0.0.0/26
Ipv4Cidr.BuddyPair halves = parent.split();                  // /25 + /25
boolean fits = parent.contains(Ipv4Address.parse("10.0.0.50"));
```

## Requirements

- JDK 21+
- Maven 3.9+ (3.8+ works)

## Build and test

```bash
mvn test
```

JUnit 5 unit tests live under `src/test/java/com/sahared/ipam/cidr/`. Optional jqwik property tests (`Ipv4CidrPropertiesTest`) run in the same `mvn test` invocation.

```bash
mvn -q test
```

## Roadmap (not in this PR)

Pools, allocate/release REST API, Postgres `cidr` + GiST exclusion, locking strategies, and IPv6 come in later weeks.
