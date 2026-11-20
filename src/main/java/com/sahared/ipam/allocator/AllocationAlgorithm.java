package com.sahared.ipam.allocator;

import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.cidr.Ipv6Cidr;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Pluggable allocate-by-size algorithm. Implementations are pure over the pool
 * CIDR and occupying blocks (ACTIVE + COOLING); persistence and locking live
 * elsewhere. IPv4 and IPv6 overloads keep family-specific types intact.
 */
public interface AllocationAlgorithm {

    AllocatorStrategyType type();

    /**
     * Next free aligned IPv4 block of {@code prefixLength}, treating {@code skipped}
     * as additional occupied (optimistic-lock candidate skip).
     */
    Optional<Ipv4Cidr> findFree(
            Ipv4Cidr pool,
            List<Ipv4Cidr> occupied,
            int prefixLength,
            Set<Ipv4Cidr> skipped);

    /**
     * Next free aligned IPv6 block of {@code prefixLength}, treating {@code skipped}
     * as additional occupied (optimistic-lock candidate skip).
     */
    Optional<Ipv6Cidr> findFree(
            Ipv6Cidr pool,
            List<Ipv6Cidr> occupied,
            int prefixLength,
            Set<Ipv6Cidr> skipped);
}
