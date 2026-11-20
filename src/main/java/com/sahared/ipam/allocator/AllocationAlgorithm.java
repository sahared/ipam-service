package com.sahared.ipam.allocator;

import com.sahared.ipam.cidr.Ipv4Cidr;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Pluggable allocate-by-size algorithm. Implementations are pure over the pool
 * CIDR and occupying blocks (ACTIVE + COOLING); persistence and locking live
 * elsewhere.
 */
public interface AllocationAlgorithm {

    AllocatorStrategyType type();

    /**
     * Next free aligned block of {@code prefixLength}, treating {@code skipped}
     * as additional occupied (optimistic-lock candidate skip).
     */
    Optional<Ipv4Cidr> findFree(
            Ipv4Cidr pool,
            List<Ipv4Cidr> occupied,
            int prefixLength,
            Set<Ipv4Cidr> skipped);
}
